from __future__ import annotations

import asyncio
import json
import logging
import os
import shutil
import sys
import tempfile
from pathlib import Path
from typing import Any

from app.asr.base import TranscriptResult
from app.config import Settings
from app.db import VoiceprintRecord
from app.voiceprint.matcher import assign_speaker_names, select_speaker_windows

logger = logging.getLogger(__name__)


class VoiceprintService:
    """
    Runs 3D-Speaker CAM++ voiceprint extraction & speaker identification in a
    short-lived, low-priority (`nice -n 15`, 1-thread) subprocess so the main
    FastAPI process keeps zero persistent AI model memory.
    """

    def __init__(self, settings: Settings) -> None:
        self._enabled_flag = settings.voiceprint_enabled
        self._model_path = settings.voiceprint_model_path.strip()
        self._ffmpeg_path = settings.ffmpeg_path.strip() or "ffmpeg"
        self._threshold = settings.voiceprint_threshold
        self._timeout_sec = settings.voiceprint_timeout_sec
        self._server_root = str(Path(__file__).resolve().parents[2])

    @property
    def is_available(self) -> bool:
        if not self._enabled_flag:
            return False
        if not self._model_path or not Path(self._model_path).is_file():
            return False
        return bool(shutil.which(self._ffmpeg_path) or Path(self._ffmpeg_path).is_file())

    async def extract_embedding_from_bytes(
        self,
        data: bytes,
        *,
        file_ext: str = "m4a",
    ) -> list[float] | None:
        if not self.is_available:
            return None

        clean_ext = file_ext.strip().lstrip(".").lower() or "m4a"
        with tempfile.NamedTemporaryFile(suffix=f".{clean_ext}", delete=False) as tmp:
            tmp.write(data)
            tmp_path = tmp.name

        try:
            resp = await self._run_worker(
                {
                    "op": "extract_file",
                    "model_path": self._model_path,
                    "ffmpeg_path": self._ffmpeg_path,
                    "file_path": tmp_path,
                    "max_duration_sec": 45.0,
                },
            )
            emb = resp.get("embedding")
            if isinstance(emb, list) and emb:
                return [float(x) for x in emb]
            return None
        finally:
            try:
                os.unlink(tmp_path)
            except OSError:
                pass

    async def extract_speaker_embeddings_from_url(
        self,
        *,
        audio_url: str,
        transcript: TranscriptResult,
        target_speakers: set[str],
    ) -> dict[str, list[float]]:
        """Extract 192-dim embeddings for specific speakers in an existing recording."""
        if not self.is_available or not target_speakers:
            return {}
        filtered = [u for u in transcript.utterances if u.speaker in target_speakers]
        windows = select_speaker_windows(filtered)
        if not windows:
            return {}
        resp = await self._run_worker(
            {
                "op": "identify_speakers",
                "model_path": self._model_path,
                "ffmpeg_path": self._ffmpeg_path,
                "audio_url": audio_url,
                "windows": {
                    spk: [[s, e] for s, e in clips]
                    for spk, clips in windows.items()
                },
            },
        )
        return resp.get("embeddings") or {}

    async def identify_transcript_speakers(
        self,
        *,
        audio_url: str,
        transcript: TranscriptResult,
        voiceprints: list[VoiceprintRecord],
    ) -> tuple[TranscriptResult, dict[str, tuple[str, float]]]:
        """
        Matches ASR speaker labels (e.g. Speaker 1, Speaker 2) against registered
        voiceprint embeddings and replaces matched labels in-place.
        """
        if not self.is_available or not transcript.utterances or not voiceprints:
            return transcript, {}

        registered: list[tuple[str, list[float]]] = []
        for vp in voiceprints:
            if vp.enabled and vp.embedding:
                registered.append((vp.name, vp.embedding))

        if not registered:
            return transcript, {}

        windows = select_speaker_windows(transcript.utterances)
        if not windows:
            return transcript, {}

        resp = await self._run_worker(
            {
                "op": "identify_speakers",
                "model_path": self._model_path,
                "ffmpeg_path": self._ffmpeg_path,
                "audio_url": audio_url,
                "windows": {
                    spk: [[s, e] for s, e in clips]
                    for spk, clips in windows.items()
                },
            },
        )

        worker_errors = resp.get("errors") or {}
        if worker_errors:
            logger.warning("Voiceprint worker reported partial errors: %s", worker_errors)

        speaker_embs: dict[str, list[float]] = resp.get("embeddings") or {}
        mapping, scores = assign_speaker_names(
            speaker_embs,
            registered,
            threshold=self._threshold,
        )

        if mapping:
            for u in transcript.utterances:
                if u.speaker in mapping:
                    u.speaker = mapping[u.speaker]
            logger.info("Voiceprint matched speakers: %s (scores=%s)", mapping, scores)
        else:
            logger.info("Voiceprint found no matches above %.2f (scores=%s)", self._threshold, scores)

        return transcript, scores

    async def _run_worker(self, payload: dict[str, Any]) -> dict[str, Any]:
        cmd = [sys.executable, "-m", "app.voiceprint.worker"]
        nice_bin = shutil.which("nice")
        if nice_bin:
            cmd = [nice_bin, "-n", "15", *cmd]

        env = os.environ.copy()
        env["OMP_NUM_THREADS"] = "1"
        env["OPENBLAS_NUM_THREADS"] = "1"
        env["MKL_NUM_THREADS"] = "1"

        proc = await asyncio.create_subprocess_exec(
            *cmd,
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
            cwd=self._server_root,
            env=env,
        )
        stdin_bytes = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        try:
            stdout_b, stderr_b = await asyncio.wait_for(
                proc.communicate(stdin_bytes),
                timeout=self._timeout_sec,
            )
        except asyncio.TimeoutError:
            proc.kill()
            await proc.wait()
            raise RuntimeError(f"Voiceprint subprocess timed out after {self._timeout_sec}s")

        if proc.returncode != 0:
            err_text = stderr_b.decode("utf-8", errors="replace").strip()
            raise RuntimeError(
                f"Voiceprint subprocess failed (rc={proc.returncode}): {err_text[:300]}",
            )
        return json.loads(stdout_b.decode("utf-8"))
