from __future__ import annotations

import asyncio
import json
import logging
from datetime import datetime, timezone

from app.asr.base import ASRProvider, TranscriptResult, VoiceprintSample
from app.config import Settings
from app.db import RecordingRecord, RecordingStore
from app.events.webhook import WebhookDispatcher
from app.models import JobStatus
from app.sinks.github import GitHubMarkdownSink
from app.sinks.markdown import (
    build_github_path,
    json_sibling_path,
    render_transcript_json,
    render_transcript_markdown,
    update_frontmatter_metadata,
    update_transcript_json_metadata,
)
from app.storage.base import StorageProvider
from app.voiceprint.matcher import merge_embeddings
from app.voiceprint.service import VoiceprintService

logger = logging.getLogger(__name__)


class JobPipeline:
    """
    Asynchronous processing pipeline:
      UPLOADED -> TRANSCRIBING (ASRProvider) -> COMMITTING (GitHub) -> Webhook -> COMPLETED

    Includes smart stage resume (never re-runs paid ASR if transcript is already cached in SQLite)
    and a periodic Watchdog to detect and surface stuck jobs instead of silent failures.
    """

    def __init__(
        self,
        *,
        settings: Settings,
        store: RecordingStore,
        storage: StorageProvider,
        asr: ASRProvider,
        github: GitHubMarkdownSink,
        webhooks: WebhookDispatcher,
        voiceprint: VoiceprintService | None = None,
    ) -> None:
        self._settings = settings
        self._store = store
        self._storage = storage
        self._asr = asr
        self._github = github
        self._webhooks = webhooks
        self._voiceprint = voiceprint
        self._tasks: dict[str, asyncio.Task[None]] = {}
        self._watchdog_task: asyncio.Task[None] | None = None

    def enqueue(self, recording_id: str) -> None:
        existing = self._tasks.get(recording_id)
        if existing is not None and not existing.done():
            return
        task = asyncio.create_task(self._run_job(recording_id), name=f"job-{recording_id}")
        self._tasks[recording_id] = task
        task.add_done_callback(lambda _: self._tasks.pop(recording_id, None))

    def start_watchdog(self) -> None:
        if self._watchdog_task is None or self._watchdog_task.done():
            self._watchdog_task = asyncio.create_task(self._watchdog_loop(), name="watchdog")

    async def shutdown(self) -> None:
        if self._watchdog_task is not None:
            self._watchdog_task.cancel()
            try:
                await self._watchdog_task
            except asyncio.CancelledError:
                pass
        for task in list(self._tasks.values()):
            task.cancel()
        if self._tasks:
            await asyncio.gather(*self._tasks.values(), return_exceptions=True)

    def resume_inflight_jobs(self) -> int:
        inflight = self._store.list_by_statuses(
            [JobStatus.UPLOADED, JobStatus.TRANSCRIBING, JobStatus.COMMITTING],
        )
        for rec in inflight:
            logger.info("Resuming in-flight job %s (status=%s)", rec.recording_id, rec.status)
            self.enqueue(rec.recording_id)
        return len(inflight)

    async def sync_metadata_to_github(self, recording_id: str) -> RecordingRecord | None:
        rec = self._store.get(recording_id)
        if rec is None or not self._github.enabled or not rec.github_path:
            return rec

        existing = await self._github.get_file(rec.github_path)
        if existing is None:
            return rec

        old_md, sha = existing
        new_md = update_frontmatter_metadata(
            old_md,
            title=rec.title,
            tags=rec.tags,
            note=rec.note,
        )
        if new_md == old_md:
            return rec

        result = await self._github.put_file(
            path=rec.github_path,
            content=new_md,
            commit_message=f"chore(transcript): update metadata for {rec.recording_id}",
            existing_sha=sha,
        )
        if result is not None:
            # Also sync sibling machine-readable JSON metadata if it exists
            j_path = json_sibling_path(rec.github_path)
            existing_json = await self._github.get_file(j_path)
            if existing_json is not None:
                old_j, j_sha = existing_json
                new_j = update_transcript_json_metadata(
                    old_j,
                    title=rec.title,
                    tags=rec.tags,
                    note=rec.note,
                )
                if new_j != old_j:
                    await self._github.put_file(
                        path=j_path,
                        content=new_j,
                        commit_message=f"chore(transcript): update json metadata for {rec.recording_id}",
                        existing_sha=j_sha,
                    )
            return self._store.update_fields(
                recording_id,
                github_sha=result.sha,
                github_url=result.html_url,
            )
        return rec

    async def label_speakers_and_enroll(
        self,
        *,
        recording_id: str,
        mapping: dict[str, str],
        enroll_voiceprint: bool = True,
    ) -> tuple[RecordingRecord, dict[str, str], list[str]]:
        """
        Relabels speakers (e.g. {'Speaker 1': '我', 'Speaker 2': '张总'}) in a completed recording:
        1. Optionally extracts each labeled speaker's embedding from the recording's audio and
           stores/blends it into the `voiceprints` table for automatic future recognition.
        2. Updates SQLite transcript_json and rewrites both GitHub .md and .json files.
        """
        import uuid

        rec = self._store.get(recording_id)
        if rec is None:
            raise KeyError(f"Recording not found: {recording_id}")
        if not rec.transcript_json:
            raise ValueError("该录音尚未完成转写，无法标注说话人")

        clean_map = {
            k.strip(): v.strip()
            for k, v in mapping.items()
            if k.strip() and v.strip()
        }
        if not clean_map:
            raise ValueError("mapping 不能为空")

        transcript = TranscriptResult.from_dict(json.loads(rec.transcript_json))
        enrolled_names: list[str] = []

        # 1. Extract & enroll voiceprints BEFORE mutating speaker labels
        if (
            enroll_voiceprint
            and self._voiceprint is not None
            and self._voiceprint.is_available
            and rec.storage_key
        ):
            download_url = self._storage.presign_download(rec.storage_key)
            extracted = await self._voiceprint.extract_speaker_embeddings_from_url(
                audio_url=download_url,
                transcript=transcript,
                target_speakers=set(clean_map.keys()),
            )
            for orig_spk, emb in extracted.items():
                real_name = clean_map.get(orig_spk)
                if not real_name or not emb:
                    continue
                existing_vp = self._store.get_voiceprint_by_name(real_name)
                if existing_vp is not None:
                    merged_emb = merge_embeddings(existing_vp.embedding, emb)
                    self._store.create_voiceprint(
                        vp_id=existing_vp.id,
                        name=real_name,
                        storage_key=existing_vp.storage_key,
                        storage_uri=existing_vp.storage_uri,
                        tencent_voiceprint_id=existing_vp.tencent_voiceprint_id,
                        embedding=merged_emb,
                    )
                else:
                    self._store.create_voiceprint(
                        vp_id=f"vp_{uuid.uuid4().hex[:10]}",
                        name=real_name,
                        storage_key=rec.storage_key,
                        storage_uri=rec.storage_uri or "",
                        embedding=emb,
                    )
                enrolled_names.append(real_name)

        # 2. Apply label mapping to all utterances
        applied: dict[str, str] = {}
        for u in transcript.utterances:
            if u.speaker in clean_map:
                applied[u.speaker] = clean_map[u.speaker]
                u.speaker = clean_map[u.speaker]

        rec = self._store.update_fields(
            recording_id,
            transcript_json=json.dumps(transcript.to_dict(), ensure_ascii=False),
            speakers_count=len({u.speaker for u in transcript.utterances}) or rec.speakers_count,
        )

        # 3. Rewrite GitHub .md and sibling .json with updated speaker names
        if self._github.enabled and rec.github_path:
            j_path = json_sibling_path(rec.github_path)
            new_md = render_transcript_markdown(
                rec,
                transcript,
                tz_name=self._settings.display_timezone,
                json_path=j_path,
            )
            new_json = render_transcript_json(
                rec,
                transcript,
                tz_name=self._settings.display_timezone,
                markdown_path=rec.github_path,
            )
            await self._github.put_file(
                path=j_path,
                content=new_json,
                commit_message=f"chore(transcript): label speakers in json for {rec.recording_id}",
            )
            commit_res = await self._github.put_file(
                path=rec.github_path,
                content=new_md,
                commit_message=f"chore(transcript): label speakers for {rec.recording_id}",
            )
            if commit_res is not None:
                rec = self._store.update_fields(
                    recording_id,
                    github_sha=commit_res.sha,
                    github_url=commit_res.html_url,
                )

        return rec, applied, enrolled_names

    async def _run_job(self, recording_id: str) -> None:
        rec = self._store.get(recording_id)
        if rec is None:
            return

        # Stage 1: Commercial ASR (skip if already cached in SQLite)
        transcript: TranscriptResult
        if rec.transcript_json:
            transcript = TranscriptResult.from_dict(json.loads(rec.transcript_json))
        else:
            try:
                rec = self._store.update_fields(
                    recording_id,
                    status=JobStatus.TRANSCRIBING.value,
                    asr_provider=self._asr.name,
                    error_stage=None,
                    error_message=None,
                )
                download_url = self._storage.presign_download(rec.storage_key)
                enabled_vps = self._store.list_voiceprints(only_enabled=True)
                vp_samples = [
                    VoiceprintSample(
                        name=vp.name,
                        audio_url=self._storage.presign_download(vp.storage_key),
                        voiceprint_id=vp.tencent_voiceprint_id,
                    )
                    for vp in enabled_vps
                ]

                async def on_submitted(task_id: str) -> None:
                    self._store.update_fields(recording_id, asr_task_id=task_id)

                transcript = await self._asr.transcribe(
                    audio_url=download_url,
                    audio_format=rec.file_ext,
                    voiceprints=vp_samples,
                    on_task_submitted=on_submitted,
                )

                # Local 0-cost 3D-Speaker CAM++ voiceprint matching (runs in isolated subprocess)
                if self._voiceprint is not None and self._voiceprint.is_available and enabled_vps:
                    try:
                        transcript, _scores = await self._voiceprint.identify_transcript_speakers(
                            audio_url=download_url,
                            transcript=transcript,
                            voiceprints=enabled_vps,
                        )
                    except Exception as vp_exc:
                        logger.warning(
                            "Local voiceprint identification failed for %s (falling back to ASR labels): %s",
                            recording_id,
                            vp_exc,
                        )

                rec = self._store.update_fields(
                    recording_id,
                    transcript_json=json.dumps(transcript.to_dict(), ensure_ascii=False),
                    speakers_count=transcript.speakers_count,
                )
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                logger.exception("ASR stage failed for %s", recording_id)
                await self._mark_failed(recording_id, "asr", str(exc))
                return

        # Stage 2: Commit Markdown to GitHub (skip if already committed or GitHub disabled)
        try:
            rec = self._store.update_fields(
                recording_id,
                status=JobStatus.COMMITTING.value,
                error_stage=None,
                error_message=None,
            )
            if self._github.enabled and not rec.github_sha:
                gh_path = rec.github_path or build_github_path(
                    base_dir=self._settings.github_base_dir,
                    recording_id=rec.recording_id,
                    recorded_at=rec.recorded_at,
                    tz_name=self._settings.display_timezone,
                )
                j_path = json_sibling_path(gh_path)
                markdown = render_transcript_markdown(
                    rec,
                    transcript,
                    tz_name=self._settings.display_timezone,
                    json_path=j_path,
                )
                json_content = render_transcript_json(
                    rec,
                    transcript,
                    tz_name=self._settings.display_timezone,
                    markdown_path=gh_path,
                )
                await self._github.put_file(
                    path=j_path,
                    content=json_content,
                    commit_message=f"feat(transcript): add structured json for {rec.recording_id}",
                )
                commit_res = await self._github.put_file(
                    path=gh_path,
                    content=markdown,
                    commit_message=f"feat(transcript): add {rec.recording_id}",
                )
                if commit_res is not None:
                    rec = self._store.update_fields(
                        recording_id,
                        github_path=commit_res.path,
                        github_url=commit_res.html_url,
                        github_sha=commit_res.sha,
                    )
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            logger.exception("GitHub stage failed for %s", recording_id)
            await self._mark_failed(recording_id, "github", str(exc))
            return

        # Stage 3: Dispatch downstream Webhooks (optional)
        try:
            if self._webhooks.has_downstream_targets and not rec.webhook_delivered:
                preview = transcript.full_text[:280]
                await self._webhooks.dispatch_event(
                    "recording.completed",
                    {
                        "event": "recording.completed",
                        "recording_id": rec.recording_id,
                        "recorded_at": rec.recorded_at,
                        "duration_sec": rec.duration_sec,
                        "title": rec.title,
                        "tags": rec.tags,
                        "note": rec.note,
                        "storage_uri": rec.storage_uri,
                        "github_path": rec.github_path,
                        "github_url": rec.github_url,
                        "github_sha": rec.github_sha,
                        "speakers_count": rec.speakers_count,
                        "preview_text": preview,
                    },
                )
                rec = self._store.update_fields(recording_id, webhook_delivered=True)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            logger.exception("Webhook stage failed for %s", recording_id)
            await self._mark_failed(recording_id, "webhook", str(exc))
            return

        self._store.update_fields(
            recording_id,
            status=JobStatus.COMPLETED.value,
            error_stage=None,
            error_message=None,
        )
        logger.info("Job %s completed cleanly", recording_id)

    async def _mark_failed(self, recording_id: str, stage: str, message: str) -> None:
        short_msg = message[:500]
        self._store.update_fields(
            recording_id,
            status=JobStatus.FAILED.value,
            error_stage=stage,
            error_message=short_msg,
        )
        await self._webhooks.notify_alert(
            recording_id=recording_id,
            stage=stage,
            message=short_msg,
        )

    async def _watchdog_loop(self) -> None:
        interval = max(10, self._settings.watchdog_interval_sec)
        timeout_sec = max(60, self._settings.stuck_job_timeout_sec)
        while True:
            await asyncio.sleep(interval)
            try:
                now = datetime.now(timezone.utc)
                active = self._store.list_by_statuses(
                    [JobStatus.UPLOADED, JobStatus.TRANSCRIBING, JobStatus.COMMITTING],
                )
                for rec in active:
                    updated = datetime.fromisoformat(rec.updated_at.replace("Z", "+00:00"))
                    age_sec = (now - updated).total_seconds()
                    if age_sec > timeout_sec:
                        logger.error("Watchdog flagged stuck job %s (age=%.0fs)", rec.recording_id, age_sec)
                        running = self._tasks.get(rec.recording_id)
                        if running is not None and not running.done():
                            running.cancel()
                        await self._mark_failed(
                            rec.recording_id,
                            "watchdog",
                            f"任务在 {rec.status} 阶段超时卡死（已超过 {int(age_sec)} 秒）",
                        )
            except asyncio.CancelledError:
                raise
            except Exception as exc:  # pragma: no cover
                logger.warning("Watchdog iteration error: %s", exc)
