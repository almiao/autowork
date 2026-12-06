from __future__ import annotations

from enum import Enum
from typing import Literal

from pydantic import BaseModel, Field


class JobStatus(str, Enum):
    PENDING_UPLOAD = "PENDING_UPLOAD"
    UPLOADED = "UPLOADED"
    TRANSCRIBING = "TRANSCRIBING"
    COMMITTING = "COMMITTING"
    COMPLETED = "COMPLETED"
    FAILED = "FAILED"


class HealthResponse(BaseModel):
    status: str = "ok"
    version: str = "1.0.0"
    storage_backend: str = ""
    asr_provider: str = ""
    github_enabled: bool = False
    voiceprint_enabled: bool = False


class CreateRecordingRequest(BaseModel):
    client_id: str = Field(..., min_length=3, max_length=128)
    recorded_at: str
    duration_sec: int = Field(default=0, ge=0)
    file_size_bytes: int = Field(..., gt=0)
    mime_type: str = "audio/mp4"
    file_ext: str = "m4a"
    source: str = "app_record"
    title: str = ""
    tags: list[str] = Field(default_factory=list)
    note: str = ""
    part_size_bytes: int = Field(default=5 * 1024 * 1024, ge=1024 * 1024)


class PresignedPartDto(BaseModel):
    part_number: int
    presigned_url: str


class UploadPlanDto(BaseModel):
    mode: Literal["single", "multipart"]
    upload_id: str | None = None
    storage_key: str
    part_size_bytes: int
    parts: list[PresignedPartDto]


class CreateRecordingResponse(BaseModel):
    recording_id: str
    status: str
    upload: UploadPlanDto


class CompletedPartDto(BaseModel):
    part_number: int
    etag: str = ""


class CompleteUploadRequest(BaseModel):
    upload_id: str | None = None
    parts: list[CompletedPartDto] = Field(default_factory=list)


class CompleteUploadResponse(BaseModel):
    recording_id: str
    status: str
    storage_uri: str | None = None


class BatchStatusRequest(BaseModel):
    recording_ids: list[str] = Field(default_factory=list)


class RecordingStatusDto(BaseModel):
    recording_id: str
    status: str
    error_stage: str | None = None
    error_message: str | None = None
    github_path: str | None = None
    github_url: str | None = None
    storage_uri: str | None = None
    speakers_count: int | None = None
    updated_at: str | None = None


class BatchStatusResponse(BaseModel):
    items: list[RecordingStatusDto] = Field(default_factory=list)


class UpdateMetadataRequest(BaseModel):
    title: str = ""
    tags: list[str] = Field(default_factory=list)
    note: str = ""


class VoiceprintDto(BaseModel):
    id: str
    name: str
    storage_key: str
    storage_uri: str
    tencent_voiceprint_id: str | None = None
    has_embedding: bool = False
    enabled: bool = True
    created_at: str


class VoiceprintListResponse(BaseModel):
    items: list[VoiceprintDto] = Field(default_factory=list)


class LabelSpeakersRequest(BaseModel):
    mapping: dict[str, str] = Field(..., min_length=1)
    enroll_voiceprint: bool = True


class LabelSpeakersResponse(BaseModel):
    recording_id: str
    updated_speakers: dict[str, str]
    enrolled_voiceprints: list[str] = Field(default_factory=list)
    github_url: str | None = None
