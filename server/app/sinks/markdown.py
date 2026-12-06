from __future__ import annotations

import json
from datetime import datetime, timedelta, timezone
from zoneinfo import ZoneInfo

import yaml

from app.asr.base import TranscriptResult
from app.db import RecordingRecord


def format_ms_timestamp(ms: int) -> str:
    total_sec = max(0, ms // 1000)
    hours = total_sec // 3600
    minutes = (total_sec % 3600) // 60
    seconds = total_sec % 60
    return f"{hours:02d}:{minutes:02d}:{seconds:02d}"


def _parse_local_datetime(iso_str: str, tz_name: str) -> datetime:
    try:
        dt = datetime.fromisoformat(iso_str.replace("Z", "+00:00"))
    except ValueError:
        dt = datetime.now(timezone.utc)
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    try:
        tz = ZoneInfo(tz_name)
    except Exception:
        tz = timezone.utc
    return dt.astimezone(tz)


def build_github_path(
    *,
    base_dir: str,
    recording_id: str,
    recorded_at: str,
    tz_name: str = "Asia/Shanghai",
) -> str:
    local_dt = _parse_local_datetime(recorded_at, tz_name)
    short_id = recording_id.split("_")[-1][:8] or recording_id[:8]
    filename = f"{local_dt.strftime('%Y-%m-%d_%H%M%S')}_{short_id}.md"
    clean_base = base_dir.strip("/")
    sub_dir = f"{local_dt.year:04d}/{local_dt.month:02d}"
    return f"{clean_base}/{sub_dir}/{filename}" if clean_base else f"{sub_dir}/{filename}"


def json_sibling_path(markdown_path: str) -> str:
    if markdown_path.endswith(".md"):
        return markdown_path[:-3] + ".json"
    return markdown_path + ".json"


def render_transcript_markdown(
    record: RecordingRecord,
    transcript: TranscriptResult,
    tz_name: str = "Asia/Shanghai",
    json_path: str | None = None,
) -> str:
    local_dt = _parse_local_datetime(record.recorded_at, tz_name)
    display_title = record.title.strip() or f"录音记录 {local_dt.strftime('%Y-%m-%d %H:%M')}"

    frontmatter_data: dict[str, object] = {
        "id": record.recording_id,
        "title": display_title,
        "recorded_at": local_dt.isoformat(),
        "duration_sec": record.duration_sec,
        "speakers_count": transcript.speakers_count,
        "tags": record.tags,
        "note": record.note,
        "storage_uri": record.storage_uri or "",
        "source": record.source,
        "asr_provider": transcript.provider,
    }
    if json_path:
        frontmatter_data["json_path"] = json_path

    yaml_block = yaml.safe_dump(
        frontmatter_data,
        allow_unicode=True,
        sort_keys=False,
        default_flow_style=False,
    ).strip()

    lines: list[str] = [
        "---",
        yaml_block,
        "---",
        "",
        f"# {display_title}",
        "",
    ]
    if record.note.strip():
        lines.extend([f"> {record.note.strip()}", ""])

    lines.extend(["## Transcript", ""])

    if not transcript.utterances:
        lines.append("_（未检测到有效语音内容）_")
    else:
        for u in transcript.utterances:
            start_ts = format_ms_timestamp(u.start_ms)
            end_ts = format_ms_timestamp(max(u.end_ms, u.start_ms))
            wall_clock = (local_dt + timedelta(milliseconds=u.start_ms)).strftime("%H:%M:%S")
            lines.append(f"**[{start_ts}-{end_ts} | {wall_clock}] {u.speaker}:** {u.text}")
            lines.append("")

    return "\n".join(lines).rstrip() + "\n"


def render_transcript_json(
    record: RecordingRecord,
    transcript: TranscriptResult,
    tz_name: str = "Asia/Shanghai",
    markdown_path: str | None = None,
) -> str:
    local_dt = _parse_local_datetime(record.recorded_at, tz_name)
    display_title = record.title.strip() or f"录音记录 {local_dt.strftime('%Y-%m-%d %H:%M')}"

    utterances_payload = []
    for idx, u in enumerate(transcript.utterances, start=1):
        safe_end = max(u.end_ms, u.start_ms)
        wall_start = (local_dt + timedelta(milliseconds=u.start_ms)).isoformat()
        wall_end = (local_dt + timedelta(milliseconds=safe_end)).isoformat()
        utterances_payload.append(
            {
                "index": idx,
                "speaker": u.speaker,
                "start_ms": u.start_ms,
                "end_ms": safe_end,
                "start_time": format_ms_timestamp(u.start_ms),
                "end_time": format_ms_timestamp(safe_end),
                "wall_start": wall_start,
                "wall_end": wall_end,
                "text": u.text,
            },
        )

    doc = {
        "schema_version": 1,
        "id": record.recording_id,
        "title": display_title,
        "recorded_at": local_dt.isoformat(),
        "duration_sec": record.duration_sec,
        "speakers_count": transcript.speakers_count,
        "tags": record.tags,
        "note": record.note,
        "storage_uri": record.storage_uri or "",
        "markdown_path": markdown_path or "",
        "source": record.source,
        "asr_provider": transcript.provider,
        "full_text": transcript.full_text,
        "utterances": utterances_payload,
    }
    return json.dumps(doc, ensure_ascii=False, indent=2) + "\n"


def update_frontmatter_metadata(
    existing_markdown: str,
    *,
    title: str,
    tags: list[str],
    note: str,
) -> str:
    if not existing_markdown.startswith("---\n"):
        return existing_markdown

    end_idx = existing_markdown.find("\n---\n", 4)
    if end_idx == -1:
        return existing_markdown

    raw_yaml = existing_markdown[4:end_idx]
    body = existing_markdown[end_idx + 5 :]

    data = yaml.safe_load(raw_yaml) or {}
    if not isinstance(data, dict):
        return existing_markdown

    effective_title = title.strip() or str(data.get("title") or "")
    data["title"] = effective_title
    data["tags"] = tags
    data["note"] = note.strip()

    new_yaml = yaml.safe_dump(
        data,
        allow_unicode=True,
        sort_keys=False,
        default_flow_style=False,
    ).strip()

    body_lines = body.splitlines()
    for idx, line in enumerate(body_lines):
        if line.startswith("# "):
            if effective_title:
                body_lines[idx] = f"# {effective_title}"
            break
    updated_body = "\n".join(body_lines).rstrip() + "\n"

    return f"---\n{new_yaml}\n---\n{updated_body}"


def update_transcript_json_metadata(
    existing_json: str,
    *,
    title: str,
    tags: list[str],
    note: str,
) -> str:
    data = json.loads(existing_json)
    if not isinstance(data, dict):
        return existing_json
    if title.strip():
        data["title"] = title.strip()
    data["tags"] = tags
    data["note"] = note.strip()
    return json.dumps(data, ensure_ascii=False, indent=2) + "\n"
