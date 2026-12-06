from pathlib import Path
from urllib.parse import parse_qs, urlparse

from app.config import Settings
from app.models import CompletedPartDto
from app.storage.local import LocalStorageProvider


def test_local_storage_multipart_presign_and_merge(tmp_path: Path):
    settings = Settings(
        api_token="secret-key",
        public_base_url="https://www.envready.icu/voice-api",
        storage_backend="local",
        local_storage_dir=str(tmp_path / "audio"),
        database_path=str(tmp_path / "db.sqlite"),
    )
    provider = LocalStorageProvider(settings)

    part_size = 1024 * 1024  # 1MB
    plan = provider.create_upload_plan(
        storage_key="recordings/2026/12/rec_multi.m4a",
        file_size_bytes=2 * part_size + 100,
        mime_type="audio/mp4",
        part_size_bytes=part_size,
    )
    assert plan.mode == "multipart"
    assert plan.upload_id is not None
    assert len(plan.parts) == 3

    # Verify signatures on generated URLs and simulate part writes
    completed_parts = []
    for idx, p in enumerate(plan.parts, start=1):
        parsed = urlparse(p.presigned_url)
        qs = parse_qs(parsed.query)
        assert provider.verify_signature(
            action="put",
            storage_key=plan.storage_key,
            exp=int(qs["exp"][0]),
            sig=qs["sig"][0],
            extra=f"{plan.upload_id}:{idx}",
        )
        part_path = provider.part_file_path(plan.upload_id, idx)
        part_path.parent.mkdir(parents=True, exist_ok=True)
        part_path.write_bytes(f"chunk-{idx}-".encode("utf-8"))
        completed_parts.append(CompletedPartDto(part_number=idx, etag=f'"etag-{idx}"'))

    uri = provider.complete_upload(
        storage_key=plan.storage_key,
        upload_mode="multipart",
        upload_id=plan.upload_id,
        parts=completed_parts,
    )
    assert uri == "local://recordings/2026/12/rec_multi.m4a"
    merged = provider.target_file_path(plan.storage_key).read_bytes()
    assert merged == b"chunk-1-chunk-2-chunk-3-"
