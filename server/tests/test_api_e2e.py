from __future__ import annotations

import asyncio
from pathlib import Path
from urllib.parse import urlparse

import pytest
from fastapi.testclient import TestClient

from app.config import Settings
from app.main import create_app
from app.sinks.github import GitHubCommitResult


def _build_test_settings(tmp_path: Path) -> Settings:
    return Settings(
        api_token="test-secret-token",
        public_base_url="http://testserver",
        database_path=str(tmp_path / "shanlu.db"),
        storage_backend="local",
        local_storage_dir=str(tmp_path / "audio"),
        asr_provider="mock",
        github_token="",
        webhook_urls="",
    )


def test_auth_and_health(tmp_path: Path):
    app = create_app(_build_test_settings(tmp_path))
    with TestClient(app) as client:
        r_health = client.get("/api/v1/health")
        assert r_health.status_code == 200
        body = r_health.json()
        assert body["status"] == "ok"
        assert body["storage_backend"] == "local"
        assert body["asr_provider"] == "mock"

        # Unauthorized request must be rejected
        r_unauth = client.post("/api/v1/recordings/batch-status", json={"recording_ids": []})
        assert r_unauth.status_code == 401

        r_bad = client.post(
            "/api/v1/recordings/batch-status",
            headers={"Authorization": "Bearer wrong-token"},
            json={"recording_ids": []},
        )
        assert r_bad.status_code == 401


def test_full_recording_upload_transcribe_and_metadata_flow(tmp_path: Path):
    app = create_app(_build_test_settings(tmp_path))
    headers = {"Authorization": "Bearer test-secret-token"}

    # Stub GitHub sink in-memory to test Markdown creation + frontmatter update
    github_files: dict[str, str] = {}
    pipeline = app.state.runtime.pipeline
    github_sink = pipeline._github
    github_sink._enabled = True

    async def fake_get_file(path: str):
        if path not in github_files:
            return None
        return github_files[path], "sha-v1"

    async def fake_put_file(*, path: str, content: str, commit_message: str, existing_sha: str | None = None):
        github_files[path] = content
        return GitHubCommitResult(
            path=path,
            html_url=f"https://github.com/demo/notes/blob/main/{path}",
            sha="sha-v2" if existing_sha else "sha-v1",
        )

    github_sink.get_file = fake_get_file  # type: ignore[method-assign]
    github_sink.put_file = fake_put_file  # type: ignore[method-assign]

    # Capture webhook events
    dispatched_events: list[tuple[str, dict]] = []
    webhooks = pipeline._webhooks
    webhooks._urls = ["https://downstream.example.com/hook"]

    async def fake_dispatch(event_type: str, payload: dict):
        dispatched_events.append((event_type, payload))

    webhooks.dispatch_event = fake_dispatch  # type: ignore[method-assign]

    with TestClient(app) as client:
        # 1. Create recording & obtain presigned upload plan
        create_resp = client.post(
            "/api/v1/recordings",
            headers=headers,
            json={
                "client_id": "rec_20261206_210000_abcdef",
                "recorded_at": "2026-12-06T13:00:00Z",
                "duration_sec": 120,
                "file_size_bytes": 128,
                "mime_type": "audio/mp4",
                "file_ext": "m4a",
                "source": "app_record",
                "title": "",
                "tags": [],
                "note": "",
                "part_size_bytes": 5 * 1024 * 1024,
            },
        )
        assert create_resp.status_code == 200
        create_data = create_resp.json()
        assert create_data["recording_id"] == "rec_20261206_210000_abcdef"
        assert create_data["upload"]["mode"] == "single"
        upload_url = create_data["upload"]["parts"][0]["presigned_url"]

        # 2. Upload audio bytes directly to the presigned URL
        parsed = urlparse(upload_url)
        put_resp = client.put(
            f"{parsed.path}?{parsed.query}",
            content=b"fake-m4a-binary-payload-1234567890",
            headers={"Content-Type": "audio/mp4"},
        )
        assert put_resp.status_code == 200
        etag = put_resp.headers["ETag"]
        assert etag

        # 3. Complete upload -> triggers async Mock ASR -> GitHub commit -> Webhook
        complete_resp = client.post(
            "/api/v1/recordings/rec_20261206_210000_abcdef/complete-upload",
            headers=headers,
            json={
                "upload_id": None,
                "parts": [{"part_number": 1, "etag": etag}],
            },
        )
        assert complete_resp.status_code == 200
        assert complete_resp.json()["storage_uri"].startswith("local://recordings/2026/12/")

        # 4. Poll status until COMPLETED
        final_status = None
        for _ in range(30):
            st_resp = client.post(
                "/api/v1/recordings/batch-status",
                headers=headers,
                json={"recording_ids": ["rec_20261206_210000_abcdef"]},
            )
            assert st_resp.status_code == 200
            items = st_resp.json()["items"]
            assert len(items) == 1
            if items[0]["status"] == "COMPLETED":
                final_status = items[0]
                break
            asyncio.run(asyncio.sleep(0.05))

        assert final_status is not None
        assert final_status["speakers_count"] == 2
        assert final_status["github_path"].endswith("_abcdef.md")
        assert len(dispatched_events) == 1
        assert dispatched_events[0][0] == "recording.completed"

        # 5. Update metadata after completion -> updates GitHub frontmatter
        patch_resp = client.patch(
            "/api/v1/recordings/rec_20261206_210000_abcdef/metadata",
            headers=headers,
            json={
                "title": "荣耀闪录端到端测试",
                "tags": ["测试", "闪录"],
                "note": "全链路验证通过",
            },
        )
        assert patch_resp.status_code == 200
        saved_md = github_files[final_status["github_path"]]
        assert "title: 荣耀闪录端到端测试" in saved_md
        assert "# 荣耀闪录端到端测试" in saved_md
        assert "- 闪录" in saved_md
        assert "Speaker 1" in saved_md
