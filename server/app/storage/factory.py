from __future__ import annotations

from app.config import Settings
from app.storage.base import StorageProvider
from app.storage.local import LocalStorageProvider
from app.storage.s3 import S3CompatibleStorageProvider


def create_storage_provider(settings: Settings) -> StorageProvider:
    backend = settings.storage_backend.strip().lower()
    if backend in ("s3", "volcengine_tos", "tos", "r2", "oss"):
        return S3CompatibleStorageProvider(settings)
    if backend == "local":
        return LocalStorageProvider(settings)
    raise ValueError(f"Unsupported STORAGE_BACKEND: {settings.storage_backend}")
