from __future__ import annotations

from app.asr.base import ASRProvider
from app.asr.mock import MockASRProvider
from app.asr.tencent_asr import TencentASRProvider
from app.asr.volcengine_doubao import VolcengineDoubaoASRProvider
from app.config import Settings


def create_asr_provider(settings: Settings) -> ASRProvider:
    name = settings.asr_provider.strip().lower()
    if name in ("tencent", "tencent_asr"):
        return TencentASRProvider(settings)
    if name in ("volcengine_doubao", "doubao"):
        return VolcengineDoubaoASRProvider(settings)
    if name == "mock":
        return MockASRProvider()
    raise ValueError(f"Unsupported ASR_PROVIDER: {settings.asr_provider}")
