from __future__ import annotations

import asyncio
import time
import uuid
from typing import Any

import httpx

from app.asr.base import (
    ASRError,
    ASRProvider,
    TaskSubmittedCallback,
    TranscriptResult,
    Utterance,
    VoiceprintSample,
)
from app.config import Settings

SUBMIT_URL = "https://openspeech.bytedance.com/api/v3/auc/bigmodel/submit"
QUERY_URL = "https://openspeech.bytedance.com/api/v3/auc/bigmodel/query"

STATUS_OK = "20000000"
STATUS_PROCESSING = {"20000001", "20000002"}
STATUS_SILENT = "20000003"


def normalize_audio_format(file_ext: str) -> str:
    ext = file_ext.strip().lstrip(".").lower()
    if ext in ("m4a", "mp4", "aac"):
        return "mp3" if ext == "mp3" else "m4a"
    if ext in ("mp3", "wav", "ogg", "opus", "flac", "amr"):
        return ext
    return "m4a"


def parse_doubao_response(payload: dict[str, Any], provider_name: str = "volcengine_doubao") -> TranscriptResult:
    result_obj = payload.get("result") or {}
    full_text = str(result_obj.get("text") or "").strip()
    raw_utterances = result_obj.get("utterances") or []

    utterances: list[Utterance] = []
    speaker_map: dict[str, str] = {}

    for item in raw_utterances:
        text = str(item.get("text") or "").strip()
        if not text:
            continue
        start_ms = int(item.get("start_time") or 0)
        end_ms = int(item.get("end_time") or start_ms)

        additions = item.get("additions") or {}
        raw_speaker = additions.get("speaker")
        if raw_speaker is None:
            raw_speaker = item.get("speaker")

        if raw_speaker is not None and str(raw_speaker).strip():
            key = str(raw_speaker).strip()
            if key not in speaker_map:
                speaker_map[key] = f"Speaker {len(speaker_map) + 1}"
            speaker_label = speaker_map[key]
        else:
            speaker_label = "Speaker 1"

        utterances.append(
            Utterance(
                speaker=speaker_label,
                start_ms=max(0, start_ms),
                end_ms=max(0, end_ms),
                text=text,
            ),
        )

    if not utterances and full_text:
        utterances.append(Utterance(speaker="Speaker 1", start_ms=0, end_ms=0, text=full_text))

    speakers_count = len(speaker_map) if speaker_map else (1 if utterances else 0)
    return TranscriptResult(
        provider=provider_name,
        full_text=full_text or "\n".join(u.text for u in utterances),
        utterances=utterances,
        speakers_count=speakers_count,
        raw_payload=payload,
    )


class VolcengineDoubaoASRProvider(ASRProvider):
    """
    Volcengine Doubao BigModel Asynchronous Audio File Recognition (v3 AUC).
    Supports CN+EN code-switching, long audio (up to several hours), timestamps,
    and speaker diarization.
    """

    name = "volcengine_doubao"

    def __init__(self, settings: Settings) -> None:
        if not settings.volc_asr_app_key or not settings.volc_asr_access_key:
            raise ValueError(
                "Volcengine Doubao ASR requires VOLC_ASR_APP_KEY and VOLC_ASR_ACCESS_KEY",
            )
        self._app_key = settings.volc_asr_app_key.strip()
        self._access_key = settings.volc_asr_access_key.strip()
        self._resource_id = settings.volc_asr_resource_id.strip() or "volc.bigasr.auc"
        self._enable_speaker = settings.volc_asr_enable_speaker_info
        self._poll_interval = max(2, settings.asr_poll_interval_sec)
        self._timeout_sec = max(60, settings.asr_job_timeout_sec)

    def _headers(self, request_id: str) -> dict[str, str]:
        return {
            "Content-Type": "application/json",
            "X-Api-App-Key": self._app_key,
            "X-Api-Access-Key": self._access_key,
            "X-Api-Resource-Id": self._resource_id,
            "X-Api-Request-Id": request_id,
            "X-Api-Sequence": "-1",
        }

    async def transcribe(
        self,
        *,
        audio_url: str,
        audio_format: str,
        voiceprints: list[VoiceprintSample] | None = None,
        on_task_submitted: TaskSubmittedCallback | None = None,
    ) -> TranscriptResult:
        request_id = str(uuid.uuid4())
        submit_payload = {
            "user": {"uid": "shanlu_personal"},
            "audio": {
                "url": audio_url,
                "format": normalize_audio_format(audio_format),
            },
            "request": {
                "model_name": "bigmodel",
                "enable_itn": True,
                "enable_punc": True,
                "enable_ddc": False,
                "show_utterances": True,
                "enable_speaker_info": self._enable_speaker,
            },
        }

        async with httpx.AsyncClient(timeout=30.0) as client:
            submit_resp = await client.post(
                SUBMIT_URL,
                headers=self._headers(request_id),
                json=submit_payload,
            )
            status_code = submit_resp.headers.get("X-Api-Status-Code", "")
            api_msg = submit_resp.headers.get("X-Api-Message", submit_resp.text[:200])
            if submit_resp.status_code != 200 or status_code != STATUS_OK:
                raise ASRError(
                    f"豆包 ASR 提交失败 (HTTP {submit_resp.status_code}, code={status_code}): {api_msg}",
                )

            if on_task_submitted is not None:
                await on_task_submitted(request_id)

            deadline = time.monotonic() + self._timeout_sec
            while time.monotonic() < deadline:
                await asyncio.sleep(self._poll_interval)
                query_resp = await client.post(
                    QUERY_URL,
                    headers=self._headers(request_id),
                    json={},
                )
                q_code = query_resp.headers.get("X-Api-Status-Code", "")
                q_msg = query_resp.headers.get("X-Api-Message", query_resp.text[:200])

                if query_resp.status_code != 200:
                    raise ASRError(f"豆包 ASR 轮询 HTTP {query_resp.status_code}: {q_msg}")

                if q_code == STATUS_OK:
                    return parse_doubao_response(query_resp.json(), provider_name=self.name)

                if q_code == STATUS_SILENT:
                    return TranscriptResult(
                        provider=self.name,
                        full_text="",
                        utterances=[],
                        speakers_count=0,
                        raw_payload=query_resp.json() if query_resp.content else {},
                    )

                if q_code in STATUS_PROCESSING:
                    continue

                raise ASRError(f"豆包 ASR 转写失败 (code={q_code}): {q_msg}")

        raise ASRError(f"豆包 ASR 转写超时（超过 {self._timeout_sec} 秒）")
