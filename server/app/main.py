from __future__ import annotations

import hashlib
import logging
import uuid
from contextlib import asynccontextmanager
from dataclasses import dataclass

from fastapi import Depends, FastAPI, File, Form, HTTPException, Query, Request, Response, UploadFile, status
from fastapi.responses import FileResponse

from app.asr.factory import create_asr_provider
from app.auth import require_api_token
from app.config import Settings, get_settings
from app.db import RecordingStore
from app.events.webhook import WebhookDispatcher
from app.models import (
    BatchStatusRequest,
    BatchStatusResponse,
    CompleteUploadRequest,
    CompleteUploadResponse,
    CreateRecordingRequest,
    CreateRecordingResponse,
    HealthResponse,
    JobStatus,
    LabelSpeakersRequest,
    LabelSpeakersResponse,
    RecordingStatusDto,
    UpdateMetadataRequest,
    VoiceprintDto,
    VoiceprintListResponse,
)
from app.pipeline import JobPipeline
from app.sinks.github import GitHubMarkdownSink
from app.storage.base import StorageProvider, build_storage_key
from app.storage.factory import create_storage_provider
from app.storage.local import LocalStorageProvider
from app.voiceprint.service import VoiceprintService

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)
logger = logging.getLogger("shanlu")


@dataclass
class AppRuntime:
    settings: Settings
    store: RecordingStore
    storage: StorageProvider
    pipeline: JobPipeline


def create_app(custom_settings: Settings | None = None) -> FastAPI:
    settings = custom_settings or get_settings()
    settings.ensure_dirs()

    store = RecordingStore(settings.database_path)
    storage = create_storage_provider(settings)
    asr = create_asr_provider(settings)
    github = GitHubMarkdownSink(settings)
    webhooks = WebhookDispatcher(settings)
    voiceprint = VoiceprintService(settings)
    pipeline = JobPipeline(
        settings=settings,
        store=store,
        storage=storage,
        asr=asr,
        github=github,
        webhooks=webhooks,
        voiceprint=voiceprint,
    )
    runtime = AppRuntime(
        settings=settings,
        store=store,
        storage=storage,
        pipeline=pipeline,
    )

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        logger.info(
            "Starting ShanLu API (storage=%s, asr=%s, github=%s)",
            storage.name,
            asr.name,
            github.enabled,
        )
        pipeline.start_watchdog()
        resumed = pipeline.resume_inflight_jobs()
        if resumed:
            logger.info("Resumed %d in-flight recording job(s)", resumed)
        try:
            yield
        finally:
            await pipeline.shutdown()
            store.close()

    app = FastAPI(
        title="ShanLu Voice API",
        version="1.0.0",
        lifespan=lifespan,
    )
    app.state.runtime = runtime

    # Override settings dependency so auth uses custom_settings in tests as well
    app.dependency_overrides[get_settings] = lambda: settings

    @app.get("/api/v1/health", response_model=HealthResponse)
    async def health() -> HealthResponse:
        return HealthResponse(
            status="ok",
            version="1.0.0",
            storage_backend=storage.name,
            asr_provider=asr.name,
            github_enabled=github.enabled,
            voiceprint_enabled=voiceprint.is_available,
        )

    @app.post(
        "/api/v1/recordings",
        response_model=CreateRecordingResponse,
        dependencies=[Depends(require_api_token)],
    )
    async def create_recording(req: CreateRecordingRequest) -> CreateRecordingResponse:
        existing = store.get(req.client_id)
        storage_key = (
            existing.storage_key
            if existing is not None and existing.storage_key
            else build_storage_key(
                prefix=settings.s3_key_prefix,
                recording_id=req.client_id,
                file_ext=req.file_ext,
                recorded_at=req.recorded_at,
            )
        )

        try:
            plan = storage.create_upload_plan(
                storage_key=storage_key,
                file_size_bytes=req.file_size_bytes,
                mime_type=req.mime_type,
                part_size_bytes=req.part_size_bytes,
            )
        except Exception as exc:
            logger.exception("Failed to create upload plan for %s", req.client_id)
            raise HTTPException(
                status_code=status.HTTP_502_BAD_GATEWAY,
                detail=f"生成上传凭证失败: {exc}",
            ) from exc

        rec = store.upsert_created(
            recording_id=req.client_id,
            recorded_at=req.recorded_at,
            duration_sec=req.duration_sec,
            file_size_bytes=req.file_size_bytes,
            mime_type=req.mime_type,
            file_ext=req.file_ext,
            source=req.source,
            title=req.title,
            tags=req.tags,
            note=req.note,
            storage_backend=storage.name,
            storage_key=storage_key,
            upload_mode=plan.mode,
            upload_id=plan.upload_id,
        )
        return CreateRecordingResponse(
            recording_id=rec.recording_id,
            status=rec.status,
            upload=plan,
        )

    @app.post(
        "/api/v1/recordings/{recording_id}/complete-upload",
        response_model=CompleteUploadResponse,
        dependencies=[Depends(require_api_token)],
    )
    async def complete_upload(
        recording_id: str,
        req: CompleteUploadRequest,
    ) -> CompleteUploadResponse:
        rec = store.get(recording_id)
        if rec is None:
            raise HTTPException(status_code=404, detail="Recording not found")

        try:
            storage_uri = storage.complete_upload(
                storage_key=rec.storage_key,
                upload_mode=rec.upload_mode,
                upload_id=req.upload_id or rec.upload_id,
                parts=req.parts,
            )
        except Exception as exc:
            logger.exception("Failed to finalize upload for %s", recording_id)
            store.update_fields(
                recording_id,
                status=JobStatus.FAILED.value,
                error_stage="upload",
                error_message=f"完成上传校验失败: {exc}",
            )
            raise HTTPException(
                status_code=status.HTTP_400_BAD_REQUEST,
                detail=f"完成上传失败: {exc}",
            ) from exc

        updated = store.update_fields(
            recording_id,
            storage_uri=storage_uri,
            status=JobStatus.UPLOADED.value,
            error_stage=None,
            error_message=None,
        )
        pipeline.enqueue(recording_id)
        return CompleteUploadResponse(
            recording_id=updated.recording_id,
            status=JobStatus.TRANSCRIBING.value,
            storage_uri=storage_uri,
        )

    @app.get(
        "/api/v1/recordings/{recording_id}",
        response_model=RecordingStatusDto,
        dependencies=[Depends(require_api_token)],
    )
    async def get_recording(recording_id: str) -> RecordingStatusDto:
        rec = store.get(recording_id)
        if rec is None:
            raise HTTPException(status_code=404, detail="Recording not found")
        return rec.to_status_dto()

    @app.post(
        "/api/v1/recordings/batch-status",
        response_model=BatchStatusResponse,
        dependencies=[Depends(require_api_token)],
    )
    async def batch_status(req: BatchStatusRequest) -> BatchStatusResponse:
        records = store.get_many(req.recording_ids)
        return BatchStatusResponse(items=[r.to_status_dto() for r in records])

    @app.post(
        "/api/v1/recordings/{recording_id}/retry",
        response_model=RecordingStatusDto,
        dependencies=[Depends(require_api_token)],
    )
    async def retry_recording(recording_id: str) -> RecordingStatusDto:
        rec = store.get(recording_id)
        if rec is None:
            raise HTTPException(status_code=404, detail="Recording not found")
        if not rec.storage_uri:
            raise HTTPException(
                status_code=400,
                detail="Audio file not uploaded yet; re-upload from client",
            )
        updated = store.update_fields(
            recording_id,
            status=JobStatus.UPLOADED.value,
            error_stage=None,
            error_message=None,
        )
        pipeline.enqueue(recording_id)
        return updated.to_status_dto()

    @app.post(
        "/api/v1/recordings/{recording_id}/label-speakers",
        response_model=LabelSpeakersResponse,
        dependencies=[Depends(require_api_token)],
    )
    async def label_speakers(
        recording_id: str,
        req: LabelSpeakersRequest,
    ) -> LabelSpeakersResponse:
        try:
            rec, applied, enrolled = await pipeline.label_speakers_and_enroll(
                recording_id=recording_id,
                mapping=req.mapping,
                enroll_voiceprint=req.enroll_voiceprint,
            )
        except KeyError as exc:
            raise HTTPException(status_code=404, detail=str(exc)) from exc
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        except Exception as exc:
            logger.exception("Failed labeling speakers for %s", recording_id)
            raise HTTPException(status_code=502, detail=f"标注说话人失败: {exc}") from exc

        return LabelSpeakersResponse(
            recording_id=rec.recording_id,
            updated_speakers=applied,
            enrolled_voiceprints=enrolled,
            github_url=rec.github_url,
        )

    # ------------------------------------------------------------------
    # Custom Voiceprint Management (stored in TOS/S3 or Local, used by Tencent ASR)
    # ------------------------------------------------------------------
    @app.get(
        "/api/v1/voiceprints",
        response_model=VoiceprintListResponse,
        dependencies=[Depends(require_api_token)],
    )
    async def list_voiceprints() -> VoiceprintListResponse:
        vps = store.list_voiceprints()
        return VoiceprintListResponse(
            items=[
                VoiceprintDto(
                    id=v.id,
                    name=v.name,
                    storage_key=v.storage_key,
                    storage_uri=v.storage_uri,
                    tencent_voiceprint_id=v.tencent_voiceprint_id,
                    has_embedding=bool(v.embedding),
                    enabled=v.enabled,
                    created_at=v.created_at,
                )
                for v in vps
            ],
        )

    @app.post(
        "/api/v1/voiceprints",
        response_model=VoiceprintDto,
        dependencies=[Depends(require_api_token)],
    )
    async def upload_voiceprint(
        name: str = Form(..., min_length=1, max_length=30),
        file: UploadFile = File(...),
    ) -> VoiceprintDto:
        raw = await file.read()
        if not raw:
            raise HTTPException(status_code=400, detail="声纹样本音频为空")
        if len(raw) > 10 * 1024 * 1024:
            raise HTTPException(status_code=400, detail="声纹样本音频不能超过 10MB（建议 10–30 秒清晰人声）")

        filename = file.filename or "sample.m4a"
        ext = filename.rsplit(".", 1)[-1].lower() if "." in filename else "m4a"
        if ext not in ("m4a", "wav", "mp3", "aac", "ogg", "flac", "pcm"):
            ext = "m4a"
        vp_id = f"vp_{uuid.uuid4().hex[:10]}"
        storage_key = f"voiceprints/{vp_id}.{ext}"
        mime = file.content_type or "audio/mp4"

        storage_uri = storage.put_bytes(storage_key, raw, mime_type=mime)
        embedding: list[float] | None = None
        if voiceprint.is_available:
            try:
                embedding = await voiceprint.extract_embedding_from_bytes(raw, file_ext=ext)
            except Exception as exc:
                logger.warning("Failed extracting voiceprint embedding for %s: %s", name, exc)
                raise HTTPException(
                    status_code=400,
                    detail=f"提取声纹向量失败（请上传 3–30 秒清晰人声）：{exc}",
                ) from exc

        rec = store.create_voiceprint(
            vp_id=vp_id,
            name=name.strip(),
            storage_key=storage_key,
            storage_uri=storage_uri,
            embedding=embedding,
        )
        return VoiceprintDto(
            id=rec.id,
            name=rec.name,
            storage_key=rec.storage_key,
            storage_uri=rec.storage_uri,
            tencent_voiceprint_id=rec.tencent_voiceprint_id,
            has_embedding=bool(rec.embedding),
            enabled=rec.enabled,
            created_at=rec.created_at,
        )

    @app.delete(
        "/api/v1/voiceprints/{vp_id}",
        dependencies=[Depends(require_api_token)],
    )
    async def delete_voiceprint(vp_id: str) -> dict[str, bool]:
        deleted = store.delete_voiceprint(vp_id)
        if not deleted:
            raise HTTPException(status_code=404, detail="Voiceprint not found")
        return {"deleted": True}

    @app.patch(
        "/api/v1/recordings/{recording_id}/metadata",
        response_model=RecordingStatusDto,
        dependencies=[Depends(require_api_token)],
    )
    async def update_metadata(
        recording_id: str,
        req: UpdateMetadataRequest,
    ) -> RecordingStatusDto:
        rec = store.get(recording_id)
        if rec is None:
            raise HTTPException(status_code=404, detail="Recording not found")

        updated = store.update_fields(
            recording_id,
            title=req.title.strip(),
            tags=[t.strip() for t in req.tags if t.strip()],
            note=req.note.strip(),
        )
        try:
            synced = await pipeline.sync_metadata_to_github(recording_id)
            if synced is not None:
                updated = synced
        except Exception as exc:
            logger.exception("Failed updating GitHub frontmatter for %s", recording_id)
            raise HTTPException(
                status_code=status.HTTP_502_BAD_GATEWAY,
                detail=f"元信息已保存但更新 GitHub 失败: {exc}",
            ) from exc
        return updated.to_status_dto()

    @app.post(
        "/api/v1/recordings/{recording_id}/label-speakers",
        response_model=LabelSpeakersResponse,
        dependencies=[Depends(require_api_token)],
    )
    async def label_speakers(
        recording_id: str,
        req: LabelSpeakersRequest,
    ) -> LabelSpeakersResponse:
        try:
            rec, applied, enrolled = await pipeline.label_speakers_and_enroll(
                recording_id=recording_id,
                mapping=req.mapping,
                enroll_voiceprint=req.enroll_voiceprint,
            )
        except KeyError as exc:
            raise HTTPException(status_code=404, detail=str(exc)) from exc
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        except Exception as exc:
            logger.exception("Failed labeling speakers for %s", recording_id)
            raise HTTPException(status_code=502, detail=f"标注说话人失败: {exc}") from exc

        return LabelSpeakersResponse(
            recording_id=rec.recording_id,
            updated_speakers=applied,
            enrolled_voiceprints=enrolled,
            github_url=rec.github_url,
        )

    # ------------------------------------------------------------------
    # Custom Voiceprint Management (stored in TOS/S3 or Local, used by Tencent ASR)
    # ------------------------------------------------------------------
    @app.get(
        "/api/v1/voiceprints",
        response_model=VoiceprintListResponse,
        dependencies=[Depends(require_api_token)],
    )
    async def list_voiceprints() -> VoiceprintListResponse:
        vps = store.list_voiceprints()
        return VoiceprintListResponse(
            items=[
                VoiceprintDto(
                    id=v.id,
                    name=v.name,
                    storage_key=v.storage_key,
                    storage_uri=v.storage_uri,
                    tencent_voiceprint_id=v.tencent_voiceprint_id,
                    has_embedding=bool(v.embedding),
                    enabled=v.enabled,
                    created_at=v.created_at,
                )
                for v in vps
            ],
        )

    @app.post(
        "/api/v1/voiceprints",
        response_model=VoiceprintDto,
        dependencies=[Depends(require_api_token)],
    )
    async def upload_voiceprint(
        name: str = Form(..., min_length=1, max_length=30),
        file: UploadFile = File(...),
    ) -> VoiceprintDto:
        raw = await file.read()
        if not raw:
            raise HTTPException(status_code=400, detail="声纹样本音频为空")
        if len(raw) > 10 * 1024 * 1024:
            raise HTTPException(status_code=400, detail="声纹样本音频不能超过 10MB（建议 10–30 秒清晰人声）")

        filename = file.filename or "sample.m4a"
        ext = filename.rsplit(".", 1)[-1].lower() if "." in filename else "m4a"
        if ext not in ("m4a", "wav", "mp3", "aac", "ogg", "flac", "pcm"):
            ext = "m4a"
        vp_id = f"vp_{uuid.uuid4().hex[:10]}"
        storage_key = f"voiceprints/{vp_id}.{ext}"
        mime = file.content_type or "audio/mp4"

        storage_uri = storage.put_bytes(storage_key, raw, mime_type=mime)
        embedding: list[float] | None = None
        if voiceprint.is_available:
            try:
                embedding = await voiceprint.extract_embedding_from_bytes(raw, file_ext=ext)
            except Exception as exc:
                logger.warning("Failed extracting voiceprint embedding for %s: %s", name, exc)
                raise HTTPException(
                    status_code=400,
                    detail=f"提取声纹向量失败（请上传 3–30 秒清晰人声）：{exc}",
                ) from exc

        rec = store.create_voiceprint(
            vp_id=vp_id,
            name=name.strip(),
            storage_key=storage_key,
            storage_uri=storage_uri,
            embedding=embedding,
        )
        return VoiceprintDto(
            id=rec.id,
            name=rec.name,
            storage_key=rec.storage_key,
            storage_uri=rec.storage_uri,
            tencent_voiceprint_id=rec.tencent_voiceprint_id,
            has_embedding=bool(rec.embedding),
            enabled=rec.enabled,
            created_at=rec.created_at,
        )

    @app.delete(
        "/api/v1/voiceprints/{vp_id}",
        dependencies=[Depends(require_api_token)],
    )
    async def delete_voiceprint(vp_id: str) -> dict[str, bool]:
        deleted = store.delete_voiceprint(vp_id)
        if not deleted:
            raise HTTPException(status_code=404, detail="Voiceprint not found")
        return {"deleted": True}

    # ------------------------------------------------------------------
    # LocalStorageProvider signed HTTP PUT / GET routes (used when STORAGE_BACKEND=local)
    # ------------------------------------------------------------------
    @app.put("/api/v1/local-storage/upload/{storage_key:path}")
    async def local_storage_upload(
        storage_key: str,
        request: Request,
        exp: int = Query(...),
        sig: str = Query(...),
        mode: str = Query("single"),
        upload_id: str | None = Query(None),
        part_number: int | None = Query(None),
    ) -> Response:
        if not isinstance(storage, LocalStorageProvider):
            raise HTTPException(status_code=404, detail="Local storage backend is not active")

        extra = "single" if mode == "single" else f"{upload_id}:{part_number}"
        if not storage.verify_signature(
            action="put",
            storage_key=storage_key,
            exp=exp,
            sig=sig,
            extra=extra,
        ):
            raise HTTPException(status_code=403, detail="Invalid or expired upload signature")

        if mode == "multipart":
            if not upload_id or part_number is None:
                raise HTTPException(status_code=400, detail="Missing upload_id or part_number")
            dest = storage.part_file_path(upload_id, part_number)
        else:
            dest = storage.target_file_path(storage_key)

        dest.parent.mkdir(parents=True, exist_ok=True)
        hasher = hashlib.md5()
        with dest.open("wb") as f:
            async for chunk in request.stream():
                if chunk:
                    f.write(chunk)
                    hasher.update(chunk)

        etag = f'"{hasher.hexdigest()}"'
        return Response(status_code=200, headers={"ETag": etag})

    @app.get("/api/v1/local-storage/download/{storage_key:path}")
    async def local_storage_download(
        storage_key: str,
        exp: int = Query(...),
        sig: str = Query(...),
    ) -> FileResponse:
        if not isinstance(storage, LocalStorageProvider):
            raise HTTPException(status_code=404, detail="Local storage backend is not active")

        if not storage.verify_signature(
            action="get",
            storage_key=storage_key,
            exp=exp,
            sig=sig,
        ):
            raise HTTPException(status_code=403, detail="Invalid or expired download signature")

        file_path = storage.target_file_path(storage_key)
        if not file_path.exists():
            raise HTTPException(status_code=404, detail="File not found")
        return FileResponse(path=file_path, media_type="application/octet-stream")

    return app


app = create_app()
