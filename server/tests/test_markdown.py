from app.asr.base import TranscriptResult, Utterance
from app.db import RecordingRecord
from app.sinks.markdown import (
    build_github_path,
    format_ms_timestamp,
    render_transcript_markdown,
    update_frontmatter_metadata,
)


def _sample_record() -> RecordingRecord:
    return RecordingRecord(
        recording_id="rec_20261206_171500_a1b2c3",
        recorded_at="2026-12-06T09:15:00Z",
        duration_sec=3720,
        file_size_bytes=22_000_000,
        mime_type="audio/mp4",
        file_ext="m4a",
        source="app_record",
        title="架构评审",
        tags=["会议", "Q4"],
        note="确认了10分钟分段",
        storage_backend="s3",
        storage_key="recordings/2026/12/rec_20261206_171500_a1b2c3.m4a",
        storage_uri="s3://voice-bucket/recordings/2026/12/rec_20261206_171500_a1b2c3.m4a",
        upload_mode="multipart",
        upload_id="up_1",
        status="COMMITTING",
        error_stage=None,
        error_message=None,
        asr_provider="volcengine_doubao",
        asr_task_id="task_1",
        transcript_json=None,
        speakers_count=2,
        github_path=None,
        github_url=None,
        github_sha=None,
        webhook_delivered=False,
        created_at="2026-12-06T09:15:00Z",
        updated_at="2026-12-06T09:20:00Z",
    )


def test_format_ms_timestamp():
    assert format_ms_timestamp(0) == "00:00:00"
    assert format_ms_timestamp(65_000) == "00:01:05"
    assert format_ms_timestamp(3_661_000) == "01:01:01"


def test_build_github_path_uses_display_timezone():
    path = build_github_path(
        base_dir="transcripts",
        recording_id="rec_20261206_171500_a1b2c3",
        recorded_at="2026-12-06T09:15:00Z",
        tz_name="Asia/Shanghai",
    )
    assert path == "transcripts/2026/12/2026-12-06_171500_a1b2c3.md"


def test_render_and_update_frontmatter():
    rec = _sample_record()
    transcript = TranscriptResult(
        provider="volcengine_doubao",
        full_text="你好\n收到",
        utterances=[
            Utterance(speaker="Speaker 1", start_ms=2000, end_ms=5000, text="你好"),
            Utterance(speaker="Speaker 2", start_ms=6000, end_ms=8000, text="收到"),
        ],
        speakers_count=2,
        raw_payload={},
    )
    md = render_transcript_markdown(rec, transcript, tz_name="Asia/Shanghai")
    assert "storage_uri: s3://voice-bucket/recordings/2026/12/rec_20261206_171500_a1b2c3.m4a" in md
    assert "# 架构评审" in md
    assert "**[00:00:02] Speaker 1:** 你好" in md

    updated = update_frontmatter_metadata(
        md,
        title="Q4 架构终审",
        tags=["重要", "架构"],
        note="新增待办：上线 VPS",
    )
    assert "title: Q4 架构终审" in updated
    assert "# Q4 架构终审" in updated
    assert "- 重要" in updated
    assert "note: 新增待办：上线 VPS" in updated
    # Transcript body remains completely intact
    assert "**[00:00:02] Speaker 1:** 你好" in updated
    assert "**[00:00:06] Speaker 2:** 收到" in updated
