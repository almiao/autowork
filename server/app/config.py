from __future__ import annotations

from functools import lru_cache
from pathlib import Path

from pydantic import Field
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # Server
    host: str = "127.0.0.1"
    port: int = 8787
    public_base_url: str = "https://www.envready.icu/voice-api"
    api_token: str = "dev-insecure-token"
    database_path: str = "./data/shanlu.db"
    display_timezone: str = "Asia/Shanghai"

    # Storage (s3 | local)
    storage_backend: str = "local"
    s3_endpoint_url: str = ""
    s3_region: str = "cn-beijing"
    s3_bucket: str = ""
    s3_access_key_id: str = ""
    s3_secret_access_key: str = ""
    s3_addressing_style: str = "virtual"
    s3_key_prefix: str = "recordings"
    storage_upload_expire_sec: int = 3600
    storage_download_expire_sec: int = 7200
    local_storage_dir: str = "./data/audio"

    # ASR (tencent | volcengine_doubao | mock) — defaults to mock when no .env is present
    asr_provider: str = "mock"
    volc_asr_app_key: str = ""
    volc_asr_access_key: str = ""
    volc_asr_resource_id: str = "volc.bigasr.auc"
    volc_asr_enable_speaker_info: bool = True
    # Tencent Cloud ASR (1093/37823 CreateRecTask + SpeakerDiarization / VoicePrint)
    tencent_secret_id: str = ""
    tencent_secret_key: str = ""
    tencent_asr_region: str = ""
    tencent_asr_engine: str = "16k_zh_en_2.0"
    tencent_speaker_diarization: int = 1
    asr_poll_interval_sec: int = 5
    asr_job_timeout_sec: int = 3600

    # GitHub Transcript Sink
    github_token: str = ""
    github_owner: str = ""
    github_repo: str = ""
    github_branch: str = "main"
    github_base_dir: str = "transcripts"

    # Downstream Webhooks & Optional Alert
    webhook_urls: str = ""
    webhook_secret: str = ""
    alert_webhook_url: str = ""

    # Watchdog
    watchdog_interval_sec: int = 60
    stuck_job_timeout_sec: int = 4200

    # Local 3D-Speaker CAM++ Voiceprint Identification (0-cost, isolated subprocess)
    voiceprint_enabled: bool = True
    voiceprint_model_path: str = "/opt/shanlu/models/3dspeaker_campplus.onnx"
    ffmpeg_path: str = "/opt/shanlu/bin/ffmpeg"
    voiceprint_threshold: float = 0.50
    voiceprint_timeout_sec: int = 300

    # Limits
    max_part_count: int = Field(default=500, ge=1)

    @property
    def clean_public_base_url(self) -> str:
        return self.public_base_url.strip().rstrip("/")

    @property
    def webhook_url_list(self) -> list[str]:
        return [u.strip() for u in self.webhook_urls.split(",") if u.strip()]

    @property
    def is_github_configured(self) -> bool:
        return bool(self.github_token.strip() and self.github_owner.strip() and self.github_repo.strip())

    def ensure_dirs(self) -> None:
        Path(self.database_path).parent.mkdir(parents=True, exist_ok=True)
        if self.storage_backend.lower() == "local":
            Path(self.local_storage_dir).mkdir(parents=True, exist_ok=True)


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    settings = Settings()
    settings.ensure_dirs()
    return settings
