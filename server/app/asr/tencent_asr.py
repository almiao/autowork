from __future__ import annotations

import asyncio
import hashlib
import hmac
import json
import re
import time
from datetime import datetime, timezone
from typing import Any

import httpx

from app.asr.base import (
    ASRError,
    ASRProvider,
    TaskSubmittedCallback,
    TranscriptResult,
    Utterance,
    VoiceprintSample,
)
from app.config import Settings

TENCENT_ASR_HOST = "asr.tencentcloudapi.com"
TENCENT_ASR_SERVICE = "asr"
TENCENT_ASR_VERSION = "2019-06-14"


def _hmac_sha256(key: bytes, msg: str) -> bytes:
    return hmac.new(key, msg.encode("utf-8"), hashlib.sha256).digest()


def build_tc3_headers(
    *,
    secret_id: str,
    secret_key: str,
    action: str,
    payload_str: str,
    region: str = "",
    timestamp: int | None = None,
) -> dict[str, str]:
    """Build Tencent Cloud API v3 (TC3-HMAC-SHA256) request headers using pure stdlib."""
    ts = int(time.time()) if timestamp is None else timestamp
    date = datetime.fromtimestamp(ts, tz=timezone.utc).strftime("%Y-%m-%d")

    content_type = "application/json; charset=utf-8"
    canonical_headers = (
        f"content-type:{content_type}\n"
        f"host:{TENCENT_ASR_HOST}\n"
        f"x-tc-action:{action.lower()}\n"
    )
    signed_headers = "content-type;host;x-tc-action"
    hashed_payload = hashlib.sha256(payload_str.encode("utf-8")).hexdigest()

    canonical_request = (
        "POST\n"
        "/\n"
        "\n"
        f"{canonical_headers}\n"
        f"{signed_headers}\n"
        f"{hashed_payload}"
    )

    credential_scope = f"{date}/{TENCENT_ASR_SERVICE}/tc3_request"
    hashed_canonical = hashlib.sha256(canonical_request.encode("utf-8")).hexdigest()
    string_to_sign = f"TC3-HMAC-SHA256\n{ts}\n{credential_scope}\n{hashed_canonical}"

    secret_date = _hmac_sha256(("TC3" + secret_key).encode("utf-8"), date)
    secret_service = _hmac_sha256(secret_date, TENCENT_ASR_SERVICE)
    secret_signing = _hmac_sha256(secret_service, "tc3_request")
    signature = hmac.new(
        secret_signing,
        string_to_sign.encode("utf-8"),
        hashlib.sha256,
    ).hexdigest()

    authorization = (
        f"TC3-HMAC-SHA256 Credential={secret_id}/{credential_scope}, "
        f"SignedHeaders={signed_headers}, Signature={signature}"
    )

    headers = {
        "Authorization": authorization,
        "Content-Type": content_type,
        "Host": TENCENT_ASR_HOST,
        "X-TC-Action": action,
        "X-TC-Timestamp": str(ts),
        "X-TC-Version": TENCENT_ASR_VERSION,
    }
    if region:
        headers["X-TC-Region"] = region
    return headers


def _format_speaker_label(raw_speaker: Any, numeric_map: dict[str, str]) -> str:
    if raw_speaker is None:
        return "Speaker 1"
    s = str(raw_speaker).strip()
    if not s:
        return "Speaker 1"
    # If Tencent returned a real matched RoleName / SpeakerNick (non-numeric), keep it directly!
    if not re.fullmatch(r"-?\d+", s):
        return s
    if s not in numeric_map:
        numeric_map[s] = f"Speaker {len(numeric_map) + 1}"
    return numeric_map[s]


def parse_tencent_result(data: dict[str, Any], provider_name: str = "tencent") -> TranscriptResult:
    """Parse DescribeTaskStatus Response.Data into unified TranscriptResult."""
    result_detail = data.get("ResultDetail") or []
    raw_result_text = str(data.get("Result") or "").strip()

    utterances: list[Utterance] = []
    numeric_map: dict[str, str] = {}
    unique_speakers: set[str] = set()

    for item in result_detail:
        text = str(item.get("FinalSentence") or "").strip()
        if not text:
            continue
        start_ms = int(item.get("StartMs") or 0)
        end_ms = int(item.get("EndMs") or start_ms)
        # Tencent may return RoleName / SpeakerName or SpeakerId
        raw_spk = item.get("RoleName") or item.get("SpeakerName") or item.get("SpeakerId")
        speaker = _format_speaker_label(raw_spk, numeric_map)
        unique_speakers.add(speaker)
        utterances.append(
            Utterance(
                speaker=speaker,
                start_ms=max(0, start_ms),
                end_ms=max(0, end_ms),
                text=text,
            ),
        )

    # Fallback: parse bracketed lines from Result if ResultDetail is empty
    # Example format: [0:0.420,0:4.800,0]  你好，欢迎参加评审。
    if not utterances and raw_result_text:
        line_re = re.compile(r"^\[(\d+):(\d+(?:\.\d+)?),(\d+):(\d+(?:\.\d+)?)(?:,([^\]]+))?\]\s*(.+)$")
        for line in raw_result_text.splitlines():
            line = line.strip()
            if not line:
                continue
            m = line_re.match(line)
            if m:
                start_ms = int((int(m.group(1)) * 60 + float(m.group(2))) * 1000)
                end_ms = int((int(m.group(3)) * 60 + float(m.group(4))) * 1000)
                speaker = _format_speaker_label(m.group(5), numeric_map)
                text = m.group(6).strip()
                if text:
                    unique_speakers.add(speaker)
                    utterances.append(
                        Utterance(speaker=speaker, start_ms=start_ms, end_ms=end_ms, text=text),
                    )
            else:
                unique_speakers.add("Speaker 1")
                utterances.append(Utterance(speaker="Speaker 1", start_ms=0, end_ms=0, text=line))

    full_text = "\n".join(u.text for u in utterances) if utterances else raw_result_text
    return TranscriptResult(
        provider=provider_name,
        full_text=full_text,
        utterances=utterances,
        speakers_count=len(unique_speakers),
        raw_payload=data,
    )


class TencentASRProvider(ASRProvider):
    """
    Tencent Cloud Recording File Recognition (ASR product 1093 / CreateRecTask).
    - Pulls audio directly from any presigned HTTPS URL (including Volcengine TOS).
    - Supports speaker diarization AND custom voiceprint role naming via SpeakerRoleInfo.
    """

    name = "tencent"

    def __init__(self, settings: Settings) -> None:
        if not settings.tencent_secret_id.strip() or not settings.tencent_secret_key.strip():
            raise ValueError(
                "Tencent ASR requires TENCENT_SECRET_ID and TENCENT_SECRET_KEY",
            )
        self._secret_id = settings.tencent_secret_id.strip()
        self._secret_key = settings.tencent_secret_key.strip()
        self._region = settings.tencent_asr_region.strip()
        self._engine = settings.tencent_asr_engine.strip() or "16k_zh_en_2.0"
        self._default_diarization = settings.tencent_speaker_diarization
        self._poll_interval = max(2, settings.asr_poll_interval_sec)
        self._timeout_sec = max(60, settings.asr_job_timeout_sec)

    async def _call_api(
        self,
        client: httpx.AsyncClient,
        action: str,
        payload: dict[str, Any],
    ) -> dict[str, Any]:
        payload_str = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
        headers = build_tc3_headers(
            secret_id=self._secret_id,
            secret_key=self._secret_key,
            action=action,
            payload_str=payload_str,
            region=self._region,
        )
        resp = await client.post(
            f"https://{TENCENT_ASR_HOST}/",
            content=payload_str.encode("utf-8"),
            headers=headers,
        )
        if resp.status_code != 200:
            raise ASRError(f"腾讯云 {action} HTTP {resp.status_code}: {resp.text[:240]}")

        body = resp.json()
        response_obj = body.get("Response") or {}
        if "Error" in response_obj:
            err = response_obj["Error"]
            raise ASRError(
                f"腾讯云 {action} 报错 ({err.get('Code')}): {err.get('Message')}",
            )
        return response_obj

    def _build_create_payload(
        self,
        *,
        audio_url: str,
        voiceprints: list[VoiceprintSample] | None,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "EngineModelType": self._engine,
            "ChannelNum": 1,
            "ResTextFormat": 2,
            "SourceType": 0,
            "Url": audio_url,
            "SpeakerDiarization": self._default_diarization,
            "SpeakerNumber": 0,
        }

        # Only engines that explicitly support Tencent cloud role diarization (SpeakerDiarization == 3)
        # should receive SpeakerRoleInfo. Standard engines like `16k_zh` use SpeakerDiarization == 1
        # and rely on our 0-cost local 3D-Speaker CAM++ voiceprint matcher instead.
        role_supported_engines = {"16k_zh_en", "16k_zh_en_2.0", "16k_zh_en_meeting"}
        active_vps = [vp for vp in (voiceprints or []) if vp.name.strip()]
        if active_vps and self._engine in role_supported_engines:
            if self._engine == "16k_zh_en_meeting":
                roles = [
                    {
                        "VoicePrintId": vp.voiceprint_id,
                        "SpeakerNick": vp.name.strip()[:30],
                    }
                    for vp in active_vps
                    if vp.voiceprint_id
                ]
            else:
                roles = [
                    {
                        "RoleName": vp.name.strip()[:30],
                        "RoleAudioUrl": vp.audio_url,
                    }
                    for vp in active_vps
                    if vp.audio_url
                ]
            if roles:
                payload["SpeakerDiarization"] = 3
                payload["Extra"] = json.dumps({"SpeakerRoleInfo": roles}, ensure_ascii=False)

        return payload

    async def transcribe(
        self,
        *,
        audio_url: str,
        audio_format: str,
        voiceprints: list[VoiceprintSample] | None = None,
        on_task_submitted: TaskSubmittedCallback | None = None,
    ) -> TranscriptResult:
        create_payload = self._build_create_payload(
            audio_url=audio_url,
            voiceprints=voiceprints,
        )

        async with httpx.AsyncClient(timeout=30.0) as client:
            submit_resp = await self._call_api(client, "CreateRecTask", create_payload)
            task_id = (submit_resp.get("Data") or {}).get("TaskId")
            if task_id is None:
                raise ASRError(f"腾讯云 CreateRecTask 未返回 TaskId: {submit_resp}")

            if on_task_submitted is not None:
                await on_task_submitted(str(task_id))

            deadline = time.monotonic() + self._timeout_sec
            while time.monotonic() < deadline:
                await asyncio.sleep(self._poll_interval)
                status_resp = await self._call_api(
                    client,
                    "DescribeTaskStatus",
                    {"TaskId": int(task_id)},
                )
                data = status_resp.get("Data") or {}
                task_status = int(data.get("Status", -1))

                # 0: waiting, 1: doing, 2: success, 3: failed
                if task_status == 2:
                    return parse_tencent_result(data, provider_name=self.name)
                if task_status == 3:
                    err_msg = data.get("ErrorMsg") or "未知转写失败"
                    raise ASRError(f"腾讯云 ASR 转写失败: {err_msg}")

        raise ASRError(f"腾讯云 ASR 转写超时（超过 {self._timeout_sec} 秒）")
