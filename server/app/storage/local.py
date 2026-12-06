from __future__ import annotations

import hashlib
import hmac
import math
import shutil
import time
import uuid
from pathlib import Path
from urllib.parse import urlencode

from app.config import Settings
from app.models import CompletedPartDto, PresignedPartDto, UploadPlanDto
from app.storage.base import StorageProvider


class LocalStorageProvider(StorageProvider):
    """
    Zero-external-dependency storage provider backed by the VPS filesystem.
    Issues HMAC-SHA256 signed upload/download URLs matching the exact same
    presigned HTTP PUT protocol as S3/TOS, so the Android client needs zero changes.
    """

    name = "local"

    def __init__(self, settings: Settings) -> None:
        self._root = Path(settings.local_storage_dir).resolve()
        self._root.mkdir(parents=True, exist_ok=True)
        self._parts_root = self._root / ".parts"
        self._parts_root.mkdir(parents=True, exist_ok=True)
        self._base_url = settings.clean_public_base_url
        self._secret = settings.api_token.encode("utf-8")
        self._upload_expire = settings.storage_upload_expire_sec
        self._download_expire = settings.storage_download_expire_sec

    def _safe_path(self, base: Path, rel_key: str) -> Path:
        clean = rel_key.lstrip("/")
        resolved = (base / clean).resolve()
        if base not in resolved.parents and resolved != base:
            raise ValueError("Invalid storage_key path traversal")
        return resolved

    def _sign(self, action: str, storage_key: str, exp: int, extra: str = "") -> str:
        msg = f"{action}:{storage_key}:{exp}:{extra}".encode("utf-8")
        return hmac.new(self._secret, msg, hashlib.sha256).hexdigest()

    def verify_signature(
        self,
        *,
        action: str,
        storage_key: str,
        exp: int,
        sig: str,
        extra: str = "",
    ) -> bool:
        if exp < int(time.time()):
            return False
        expected = self._sign(action, storage_key, exp, extra)
        return hmac.compare_digest(expected, sig)

    def create_upload_plan(
        self,
        *,
        storage_key: str,
        file_size_bytes: int,
        mime_type: str,
        part_size_bytes: int,
    ) -> UploadPlanDto:
        exp = int(time.time()) + self._upload_expire
        effective_part_size = max(part_size_bytes, 1024 * 1024)

        if file_size_bytes <= effective_part_size:
            sig = self._sign("put", storage_key, exp, "single")
            qs = urlencode({"exp": exp, "sig": sig, "mode": "single"})
            url = f"{self._base_url}/api/v1/local-storage/upload/{storage_key}?{qs}"
            return UploadPlanDto(
                mode="single",
                upload_id=None,
                storage_key=storage_key,
                part_size_bytes=effective_part_size,
                parts=[PresignedPartDto(part_number=1, presigned_url=url)],
            )

        upload_id = uuid.uuid4().hex
        part_count = math.ceil(file_size_bytes / effective_part_size)
        parts: list[PresignedPartDto] = []
        for part_num in range(1, part_count + 1):
            extra = f"{upload_id}:{part_num}"
            sig = self._sign("put", storage_key, exp, extra)
            qs = urlencode(
                {
                    "exp": exp,
                    "sig": sig,
                    "mode": "multipart",
                    "upload_id": upload_id,
                    "part_number": part_num,
                },
            )
            url = f"{self._base_url}/api/v1/local-storage/upload/{storage_key}?{qs}"
            parts.append(PresignedPartDto(part_number=part_num, presigned_url=url))

        return UploadPlanDto(
            mode="multipart",
            upload_id=upload_id,
            storage_key=storage_key,
            part_size_bytes=effective_part_size,
            parts=parts,
        )

    def target_file_path(self, storage_key: str) -> Path:
        return self._safe_path(self._root, storage_key)

    def part_file_path(self, upload_id: str, part_number: int) -> Path:
        safe_id = "".join(c for c in upload_id if c.isalnum())
        if not safe_id:
            raise ValueError("Invalid upload_id")
        return self._safe_path(self._parts_root, f"{safe_id}/part_{part_number:05d}")

    def complete_upload(
        self,
        *,
        storage_key: str,
        upload_mode: str,
        upload_id: str | None,
        parts: list[CompletedPartDto],
    ) -> str:
        final_path = self.target_file_path(storage_key)
        final_path.parent.mkdir(parents=True, exist_ok=True)

        if upload_mode == "multipart":
            if not upload_id or not parts:
                raise ValueError("Missing upload_id or parts for multipart local completion")
            tmp_path = final_path.with_suffix(final_path.suffix + ".merging")
            sorted_parts = sorted(parts, key=lambda p: p.part_number)
            with tmp_path.open("wb") as out_f:
                for p in sorted_parts:
                    p_path = self.part_file_path(upload_id, p.part_number)
                    if not p_path.exists():
                        raise FileNotFoundError(f"Missing uploaded part {p.part_number}")
                    with p_path.open("rb") as in_f:
                        shutil.copyfileobj(in_f, out_f, length=256 * 1024)
            tmp_path.replace(final_path)
            part_dir = self.part_file_path(upload_id, 1).parent
            shutil.rmtree(part_dir, ignore_errors=True)
        else:
            if not final_path.exists() or final_path.stat().st_size == 0:
                raise FileNotFoundError(f"Uploaded file not found: {storage_key}")

        return f"local://{storage_key}"

    def presign_download(self, storage_key: str) -> str:
        exp = int(time.time()) + self._download_expire
        sig = self._sign("get", storage_key, exp)
        qs = urlencode({"exp": exp, "sig": sig})
        return f"{self._base_url}/api/v1/local-storage/download/{storage_key}?{qs}"

    def put_bytes(self, storage_key: str, data: bytes, mime_type: str = "audio/mp4") -> str:
        path = self.target_file_path(storage_key)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        return f"local://{storage_key}"
