from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import asdict, dataclass
from typing import Any, Awaitable, Callable


class ASRError(RuntimeError):
    """Raised when commercial ASR submission, polling, or parsing fails."""


@dataclass
class Utterance:
    speaker: str
    start_ms: int
    end_ms: int
    text: str


@dataclass
class TranscriptResult:
    provider: str
    full_text: str
    utterances: list[Utterance]
    speakers_count: int
    raw_payload: dict[str, Any]

    def to_dict(self) -> dict[str, Any]:
        return {
            "provider": self.provider,
            "full_text": self.full_text,
            "speakers_count": self.speakers_count,
            "utterances": [asdict(u) for u in self.utterances],
        }

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> TranscriptResult:
        utterances = [
            Utterance(
                speaker=str(u.get("speaker", "Speaker 1")),
                start_ms=int(u.get("start_ms", 0)),
                end_ms=int(u.get("end_ms", 0)),
                text=str(u.get("text", "")),
            )
            for u in data.get("utterances", [])
        ]
        return cls(
            provider=str(data.get("provider", "unknown")),
            full_text=str(data.get("full_text", "")),
            utterances=utterances,
            speakers_count=int(data.get("speakers_count", 0)),
            raw_payload={},
        )


@dataclass
class VoiceprintSample:
    name: str
    audio_url: str
    voiceprint_id: str | None = None


TaskSubmittedCallback = Callable[[str], Awaitable[None]]


class ASRProvider(ABC):
    name: str

    @abstractmethod
    async def transcribe(
        self,
        *,
        audio_url: str,
        audio_format: str,
        voiceprints: list[VoiceprintSample] | None = None,
        on_task_submitted: TaskSubmittedCallback | None = None,
    ) -> TranscriptResult:
        """Run asynchronous long-form transcription and return diarized result."""
