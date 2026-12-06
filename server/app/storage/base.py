from __future__ import annotations

from abc import ABC, abstractmethod
from datetime import datetime, timezone

from app.models import CompletedPartDto, UploadPlanDto


def build_storage_key(prefix: str, recording_id: str, file_ext: str, recorded_at: str) -> str:
    clean_prefix = prefix.strip("/")
    clean_ext = file_ext.strip().lstrip(".").lower() or "m4a"
    try:
        dt = datetime.fromisoformat(recorded_at.replace("Z", "+00:00")).astimezone(timezone.utc)
    except ValueError:
        dt = datetime.now(timezone.utc)
    date_path = f"{dt.year:04d}/{dt.month:02d}"
    filename = f"{recording_id}.{clean_ext}"
    return f"{clean_prefix}/{date_path}/{filename}" if clean_prefix else f"{date_path}/{filename}"


class StorageProvider(ABC):
    name: str

    @abstractmethod
    def create_upload_plan(
        self,
        *,
        storage_key: str,
        file_size_bytes: int,
        mime_type: str,
        part_size_bytes: int,
    ) -> UploadPlanDto:
        """Create a single-PUT or multipart-PUT presigned upload plan."""

    @abstractmethod
    def complete_upload(
        self,
        *,
        storage_key: str,
        upload_mode: str,
        upload_id: str | None,
        parts: list[CompletedPartDto],
    ) -> str:
        """Finalize upload and return canonical storage_uri (e.g. s3://bucket/key or local://key)."""

    @abstractmethod
    def presign_download(self, storage_key: str) -> str:
        """Generate a temporary readable HTTP(S) URL for commercial ASR ingestion."""

    @abstractmethod
    def put_bytes(self, storage_key: str, data: bytes, mime_type: str = "audio/mp4") -> str:
        """Directly store small binary assets (such as <=30s voiceprint samples) and return storage_uri."""
