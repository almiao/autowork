from __future__ import annotations

import asyncio
import uuid

from app.asr.base import (
    ASRProvider,
    TaskSubmittedCallback,
    TranscriptResult,
    Utterance,
    VoiceprintSample,
)


class MockASRProvider(ASRProvider):
    """Zero-cost deterministic ASR provider for local end-to-end testing without cloud keys."""

    name = "mock"

    async def transcribe(
        self,
        *,
        audio_url: str,
        audio_format: str,
        voiceprints: list[VoiceprintSample] | None = None,
        on_task_submitted: TaskSubmittedCallback | None = None,
    ) -> TranscriptResult:
        task_id = f"mock_{uuid.uuid4().hex[:8]}"
        if on_task_submitted is not None:
            await on_task_submitted(task_id)
        await asyncio.sleep(0.05)

        utterances = [
            Utterance(
                speaker="Speaker 1",
                start_ms=1000,
                end_ms=6500,
                text="这是一条 Mock 转写测试，验证 Honor 手机一键录音到云端闭环。",
            ),
            Utterance(
                speaker="Speaker 2",
                start_ms=7000,
                end_ms=12500,
                text="收到，GitHub Markdown 与 downstream webhook 均已就绪。",
            ),
        ]
        return TranscriptResult(
            provider=self.name,
            full_text="\n".join(u.text for u in utterances),
            utterances=utterances,
            speakers_count=2,
            raw_payload={"mock": True, "audio_url": audio_url, "format": audio_format},
        )
