from __future__ import annotations

import json
import sqlite3
import threading
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from app.models import JobStatus, RecordingStatusDto


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


@dataclass
class RecordingRecord:
    recording_id: str
    recorded_at: str
    duration_sec: int
    file_size_bytes: int
    mime_type: str
    file_ext: str
    source: str
    title: str
    tags: list[str]
    note: str
    storage_backend: str
    storage_key: str
    storage_uri: str | None
    upload_mode: str
    upload_id: str | None
    status: str
    error_stage: str | None
    error_message: str | None
    asr_provider: str | None
    asr_task_id: str | None
    transcript_json: str | None
    speakers_count: int | None
    github_path: str | None
    github_url: str | None
    github_sha: str | None
    webhook_delivered: bool
    created_at: str
    updated_at: str

    def to_status_dto(self) -> RecordingStatusDto:
        return RecordingStatusDto(
            recording_id=self.recording_id,
            status=self.status,
            error_stage=self.error_stage,
            error_message=self.error_message,
            github_path=self.github_path,
            github_url=self.github_url,
            storage_uri=self.storage_uri,
            speakers_count=self.speakers_count,
            updated_at=self.updated_at,
        )


@dataclass
class VoiceprintRecord:
    id: str
    name: str
    storage_key: str
    storage_uri: str
    tencent_voiceprint_id: str | None
    embedding: list[float] | None
    enabled: bool
    created_at: str
    updated_at: str


SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS recordings (
    recording_id TEXT PRIMARY KEY,
    recorded_at TEXT NOT NULL,
    duration_sec INTEGER NOT NULL DEFAULT 0,
    file_size_bytes INTEGER NOT NULL DEFAULT 0,
    mime_type TEXT NOT NULL DEFAULT 'audio/mp4',
    file_ext TEXT NOT NULL DEFAULT 'm4a',
    source TEXT NOT NULL DEFAULT 'app_record',
    title TEXT NOT NULL DEFAULT '',
    tags_json TEXT NOT NULL DEFAULT '[]',
    note TEXT NOT NULL DEFAULT '',
    storage_backend TEXT NOT NULL DEFAULT '',
    storage_key TEXT NOT NULL DEFAULT '',
    storage_uri TEXT,
    upload_mode TEXT NOT NULL DEFAULT 'single',
    upload_id TEXT,
    status TEXT NOT NULL DEFAULT 'PENDING_UPLOAD',
    error_stage TEXT,
    error_message TEXT,
    asr_provider TEXT,
    asr_task_id TEXT,
    transcript_json TEXT,
    speakers_count INTEGER,
    github_path TEXT,
    github_url TEXT,
    github_sha TEXT,
    webhook_delivered INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_recordings_status ON recordings(status);
CREATE INDEX IF NOT EXISTS idx_recordings_updated_at ON recordings(updated_at);

CREATE TABLE IF NOT EXISTS voiceprints (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    storage_key TEXT NOT NULL,
    storage_uri TEXT NOT NULL DEFAULT '',
    tencent_voiceprint_id TEXT,
    embedding_json TEXT,
    enabled INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
"""


class RecordingStore:
    """Thread-safe lightweight SQLite (WAL) store for recording job state machine."""

    def __init__(self, db_path: str) -> None:
        Path(db_path).parent.mkdir(parents=True, exist_ok=True)
        self._db_path = db_path
        self._lock = threading.RLock()
        self._conn = sqlite3.connect(db_path, check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        with self._lock:
            self._conn.execute("PRAGMA journal_mode=WAL;")
            self._conn.execute("PRAGMA synchronous=NORMAL;")
            self._conn.executescript(SCHEMA_SQL)
            # Lightweight idempotent migration for existing databases
            vp_cols = {
                row["name"]
                for row in self._conn.execute("PRAGMA table_info(voiceprints)").fetchall()
            }
            if "embedding_json" not in vp_cols:
                self._conn.execute("ALTER TABLE voiceprints ADD COLUMN embedding_json TEXT;")
            self._conn.commit()

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    def get(self, recording_id: str) -> RecordingRecord | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM recordings WHERE recording_id = ?",
                (recording_id,),
            ).fetchone()
        return self._row_to_record(row) if row else None

    def get_many(self, recording_ids: list[str]) -> list[RecordingRecord]:
        if not recording_ids:
            return []
        placeholders = ",".join("?" for _ in recording_ids)
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM recordings WHERE recording_id IN ({placeholders})",
                tuple(recording_ids),
            ).fetchall()
        return [self._row_to_record(r) for r in rows]

    def list_by_statuses(self, statuses: list[JobStatus]) -> list[RecordingRecord]:
        if not statuses:
            return []
        placeholders = ",".join("?" for _ in statuses)
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM recordings WHERE status IN ({placeholders}) ORDER BY updated_at ASC",
                tuple(s.value for s in statuses),
            ).fetchall()
        return [self._row_to_record(r) for r in rows]

    def upsert_created(
        self,
        *,
        recording_id: str,
        recorded_at: str,
        duration_sec: int,
        file_size_bytes: int,
        mime_type: str,
        file_ext: str,
        source: str,
        title: str,
        tags: list[str],
        note: str,
        storage_backend: str,
        storage_key: str,
        upload_mode: str,
        upload_id: str | None,
    ) -> RecordingRecord:
        now = utc_now_iso()
        with self._lock:
            existing = self.get(recording_id)
            if existing is None:
                self._conn.execute(
                    """
                    INSERT INTO recordings (
                        recording_id, recorded_at, duration_sec, file_size_bytes,
                        mime_type, file_ext, source, title, tags_json, note,
                        storage_backend, storage_key, upload_mode, upload_id,
                        status, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        recording_id,
                        recorded_at,
                        duration_sec,
                        file_size_bytes,
                        mime_type,
                        file_ext,
                        source,
                        title,
                        json.dumps(tags, ensure_ascii=False),
                        note,
                        storage_backend,
                        storage_key,
                        upload_mode,
                        upload_id,
                        JobStatus.PENDING_UPLOAD.value,
                        now,
                        now,
                    ),
                )
            else:
                self._conn.execute(
                    """
                    UPDATE recordings
                    SET storage_backend = ?, storage_key = ?, upload_mode = ?, upload_id = ?,
                        file_size_bytes = ?, duration_sec = ?,
                        status = ?, error_stage = NULL, error_message = NULL,
                        updated_at = ?
                    WHERE recording_id = ?
                    """,
                    (
                        storage_backend,
                        storage_key,
                        upload_mode,
                        upload_id,
                        file_size_bytes,
                        duration_sec,
                        JobStatus.PENDING_UPLOAD.value,
                        now,
                        recording_id,
                    ),
                )
            self._conn.commit()
            result = self.get(recording_id)
            assert result is not None
            return result

    def update_fields(self, recording_id: str, **fields: Any) -> RecordingRecord:
        if "tags" in fields:
            fields["tags_json"] = json.dumps(fields.pop("tags"), ensure_ascii=False)
        if "webhook_delivered" in fields:
            fields["webhook_delivered"] = 1 if fields["webhook_delivered"] else 0
        fields["updated_at"] = utc_now_iso()

        assignments = ", ".join(f"{col} = ?" for col in fields)
        values = list(fields.values()) + [recording_id]
        with self._lock:
            self._conn.execute(
                f"UPDATE recordings SET {assignments} WHERE recording_id = ?",
                values,
            )
            self._conn.commit()
            result = self.get(recording_id)
            assert result is not None
            return result

    @staticmethod
    def _row_to_record(row: sqlite3.Row) -> RecordingRecord:
        return RecordingRecord(
            recording_id=row["recording_id"],
            recorded_at=row["recorded_at"],
            duration_sec=row["duration_sec"],
            file_size_bytes=row["file_size_bytes"],
            mime_type=row["mime_type"],
            file_ext=row["file_ext"],
            source=row["source"],
            title=row["title"],
            tags=json.loads(row["tags_json"] or "[]"),
            note=row["note"],
            storage_backend=row["storage_backend"],
            storage_key=row["storage_key"],
            storage_uri=row["storage_uri"],
            upload_mode=row["upload_mode"],
            upload_id=row["upload_id"],
            status=row["status"],
            error_stage=row["error_stage"],
            error_message=row["error_message"],
            asr_provider=row["asr_provider"],
            asr_task_id=row["asr_task_id"],
            transcript_json=row["transcript_json"],
            speakers_count=row["speakers_count"],
            github_path=row["github_path"],
            github_url=row["github_url"],
            github_sha=row["github_sha"],
            webhook_delivered=bool(row["webhook_delivered"]),
            created_at=row["created_at"],
            updated_at=row["updated_at"],
        )

    def list_voiceprints(self, *, only_enabled: bool = False) -> list[VoiceprintRecord]:
        sql = "SELECT * FROM voiceprints"
        if only_enabled:
            sql += " WHERE enabled = 1"
        sql += " ORDER BY created_at ASC"
        with self._lock:
            rows = self._conn.execute(sql).fetchall()
        return [
            VoiceprintRecord(
                id=r["id"],
                name=r["name"],
                storage_key=r["storage_key"],
                storage_uri=r["storage_uri"],
                tencent_voiceprint_id=r["tencent_voiceprint_id"],
                embedding=json.loads(r["embedding_json"]) if r["embedding_json"] else None,
                enabled=bool(r["enabled"]),
                created_at=r["created_at"],
                updated_at=r["updated_at"],
            )
            for r in rows
        ]

    def create_voiceprint(
        self,
        *,
        vp_id: str,
        name: str,
        storage_key: str,
        storage_uri: str,
        tencent_voiceprint_id: str | None = None,
        embedding: list[float] | None = None,
    ) -> VoiceprintRecord:
        now = utc_now_iso()
        emb_json = json.dumps(embedding) if embedding else None
        with self._lock:
            self._conn.execute(
                """
                INSERT OR REPLACE INTO voiceprints (
                    id, name, storage_key, storage_uri, tencent_voiceprint_id,
                    embedding_json, enabled, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?)
                """,
                (vp_id, name, storage_key, storage_uri, tencent_voiceprint_id, emb_json, now, now),
            )
            self._conn.commit()
        return VoiceprintRecord(
            id=vp_id,
            name=name,
            storage_key=storage_key,
            storage_uri=storage_uri,
            tencent_voiceprint_id=tencent_voiceprint_id,
            embedding=embedding,
            enabled=True,
            created_at=now,
            updated_at=now,
        )

    def get_voiceprint_by_name(self, name: str) -> VoiceprintRecord | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM voiceprints WHERE name = ? LIMIT 1",
                (name,),
            ).fetchone()
        if row is None:
            return None
        return VoiceprintRecord(
            id=row["id"],
            name=row["name"],
            storage_key=row["storage_key"],
            storage_uri=row["storage_uri"],
            tencent_voiceprint_id=row["tencent_voiceprint_id"],
            embedding=json.loads(row["embedding_json"]) if row["embedding_json"] else None,
            enabled=bool(row["enabled"]),
            created_at=row["created_at"],
            updated_at=row["updated_at"],
        )

    def delete_voiceprint(self, vp_id: str) -> bool:
        with self._lock:
            cur = self._conn.execute("DELETE FROM voiceprints WHERE id = ?", (vp_id,))
            self._conn.commit()
            return cur.rowcount > 0
