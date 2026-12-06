from __future__ import annotations

import math

import boto3
from botocore.config import Config

from app.config import Settings
from app.models import CompletedPartDto, PresignedPartDto, UploadPlanDto
from app.storage.base import StorageProvider


class S3CompatibleStorageProvider(StorageProvider):
    """
    Universal S3-compatible object storage provider.
    Works out of the box with Volcengine TOS (S3 endpoint), Cloudflare R2,
    Aliyun OSS, MinIO, and AWS S3 purely via .env configuration.
    """

    name = "s3"

    def __init__(self, settings: Settings) -> None:
        if not settings.s3_bucket or not settings.s3_access_key_id or not settings.s3_secret_access_key:
            raise ValueError(
                "S3 storage requires S3_BUCKET, S3_ACCESS_KEY_ID, and S3_SECRET_ACCESS_KEY",
            )
        self._bucket = settings.s3_bucket
        self._upload_expire = settings.storage_upload_expire_sec
        self._download_expire = settings.storage_download_expire_sec
        self._max_parts = settings.max_part_count

        s3_cfg: dict[str, str] = {}
        if settings.s3_addressing_style in ("virtual", "path", "auto"):
            s3_cfg["addressing_style"] = settings.s3_addressing_style

        self._client = boto3.client(
            "s3",
            endpoint_url=settings.s3_endpoint_url or None,
            region_name=settings.s3_region or "us-east-1",
            aws_access_key_id=settings.s3_access_key_id,
            aws_secret_access_key=settings.s3_secret_access_key,
            config=Config(
                signature_version="s3v4",
                s3=s3_cfg,
            ),
        )

    def create_upload_plan(
        self,
        *,
        storage_key: str,
        file_size_bytes: int,
        mime_type: str,
        part_size_bytes: int,
    ) -> UploadPlanDto:
        # S3 multipart minimum part size is 5MB except the final part
        effective_part_size = max(part_size_bytes, 5 * 1024 * 1024)

        if file_size_bytes <= effective_part_size:
            url = self._client.generate_presigned_url(
                ClientMethod="put_object",
                Params={
                    "Bucket": self._bucket,
                    "Key": storage_key,
                    "ContentType": mime_type,
                },
                ExpiresIn=self._upload_expire,
            )
            return UploadPlanDto(
                mode="single",
                upload_id=None,
                storage_key=storage_key,
                part_size_bytes=effective_part_size,
                parts=[PresignedPartDto(part_number=1, presigned_url=url)],
            )

        part_count = math.ceil(file_size_bytes / effective_part_size)
        if part_count > self._max_parts:
            effective_part_size = math.ceil(file_size_bytes / self._max_parts)
            part_count = math.ceil(file_size_bytes / effective_part_size)

        resp = self._client.create_multipart_upload(
            Bucket=self._bucket,
            Key=storage_key,
            ContentType=mime_type,
        )
        upload_id: str = resp["UploadId"]

        parts: list[PresignedPartDto] = []
        for part_num in range(1, part_count + 1):
            url = self._client.generate_presigned_url(
                ClientMethod="upload_part",
                Params={
                    "Bucket": self._bucket,
                    "Key": storage_key,
                    "UploadId": upload_id,
                    "PartNumber": part_num,
                },
                ExpiresIn=self._upload_expire,
            )
            parts.append(PresignedPartDto(part_number=part_num, presigned_url=url))

        return UploadPlanDto(
            mode="multipart",
            upload_id=upload_id,
            storage_key=storage_key,
            part_size_bytes=effective_part_size,
            parts=parts,
        )

    def complete_upload(
        self,
        *,
        storage_key: str,
        upload_mode: str,
        upload_id: str | None,
        parts: list[CompletedPartDto],
    ) -> str:
        if upload_mode == "multipart":
            if not upload_id:
                raise ValueError("Missing upload_id for multipart completion")
            if not parts:
                raise ValueError("Missing completed parts for multipart completion")
            formatted_parts = [
                {
                    "PartNumber": p.part_number,
                    "ETag": p.etag if p.etag.startswith('"') else f'"{p.etag}"',
                }
                for p in sorted(parts, key=lambda x: x.part_number)
            ]
            self._client.complete_multipart_upload(
                Bucket=self._bucket,
                Key=storage_key,
                UploadId=upload_id,
                MultipartUpload={"Parts": formatted_parts},
            )
        else:
            # Verify single object exists
            self._client.head_object(Bucket=self._bucket, Key=storage_key)

        return f"s3://{self._bucket}/{storage_key}"

    def presign_download(self, storage_key: str) -> str:
        return self._client.generate_presigned_url(
            ClientMethod="get_object",
            Params={
                "Bucket": self._bucket,
                "Key": storage_key,
            },
            ExpiresIn=self._download_expire,
        )

    def put_bytes(self, storage_key: str, data: bytes, mime_type: str = "audio/mp4") -> str:
        self._client.put_object(
            Bucket=self._bucket,
            Key=storage_key,
            Body=data,
            ContentType=mime_type,
        )
        return f"s3://{self._bucket}/{storage_key}"
