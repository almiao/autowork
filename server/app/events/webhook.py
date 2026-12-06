from __future__ import annotations

import asyncio
import hashlib
import hmac
import json
import logging
from typing import Any

import httpx

from app.config import Settings

logger = logging.getLogger(__name__)


class WebhookError(RuntimeError):
    """Raised when downstream webhook delivery fails after retries."""


class WebhookDispatcher:
    """
    Delivers HMAC-SHA256 signed JSON events to 0..N configured downstream webhooks
    with exponential backoff retries, plus optional failure alert webhook support.
    """

    def __init__(self, settings: Settings) -> None:
        self._urls = settings.webhook_url_list
        self._secret = settings.webhook_secret.strip()
        self._alert_url = settings.alert_webhook_url.strip()

    @property
    def has_downstream_targets(self) -> bool:
        return bool(self._urls)

    def sign_payload(self, raw_body: bytes) -> str:
        digest = hmac.new(self._secret.encode("utf-8"), raw_body, hashlib.sha256).hexdigest()
        return f"sha256={digest}"

    async def dispatch_event(self, event_type: str, payload: dict[str, Any]) -> None:
        if not self._urls:
            return
        raw_body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        headers = {
            "Content-Type": "application/json",
            "X-ShanLu-Event": event_type,
        }
        if self._secret:
            headers["X-ShanLu-Signature"] = self.sign_payload(raw_body)

        errors: list[str] = []
        async with httpx.AsyncClient(timeout=15.0) as client:
            for url in self._urls:
                err = await self._post_with_retry(client, url, raw_body, headers)
                if err:
                    errors.append(f"{url}: {err}")

        if errors:
            raise WebhookError("; ".join(errors))

    async def notify_alert(self, *, recording_id: str, stage: str, message: str) -> None:
        if not self._alert_url:
            return
        payload = {
            "event": "recording.failed",
            "recording_id": recording_id,
            "stage": stage,
            "message": message,
            "text": f"[闪录告警] 任务 {recording_id} 在 {stage} 阶段失败：{message}",
        }
        try:
            async with httpx.AsyncClient(timeout=10.0) as client:
                await client.post(self._alert_url, json=payload)
        except Exception as exc:  # pragma: no cover - best-effort alerting
            logger.warning("Alert webhook delivery failed: %s", exc)

    async def _post_with_retry(
        self,
        client: httpx.AsyncClient,
        url: str,
        raw_body: bytes,
        headers: dict[str, str],
        max_attempts: int = 3,
    ) -> str | None:
        last_err = "unknown error"
        for attempt in range(1, max_attempts + 1):
            try:
                resp = await client.post(url, content=raw_body, headers=headers)
                if 200 <= resp.status_code < 300:
                    return None
                last_err = f"HTTP {resp.status_code}: {resp.text[:160]}"
            except Exception as exc:
                last_err = str(exc)
            if attempt < max_attempts:
                await asyncio.sleep(2 ** (attempt - 1))
        return last_err
