from __future__ import annotations

import hashlib
import json
import sqlite3
import threading
from contextlib import closing
from datetime import date, datetime, timezone
from pathlib import Path
from typing import Any

from app.domain.models import SnapshotDoc


SCHEMA = """
PRAGMA journal_mode=WAL;

CREATE TABLE IF NOT EXISTS snapshots (
  id TEXT PRIMARY KEY,
  schema_version INTEGER NOT NULL,
  as_of TEXT NOT NULL,
  generated_at TEXT NOT NULL,
  status TEXT NOT NULL,
  payload_json TEXT NOT NULL,
  etag TEXT NOT NULL,
  ai_model TEXT,
  ai_updated_at TEXT,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_snapshots_generated_at ON snapshots(generated_at DESC);

CREATE TABLE IF NOT EXISTS runs (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  job_key TEXT NOT NULL UNIQUE,
  started_at TEXT NOT NULL,
  finished_at TEXT,
  status TEXT NOT NULL,
  snapshot_id TEXT,
  error_summary TEXT,
  stats_json TEXT
);

CREATE TABLE IF NOT EXISTS usage_daily (
  day TEXT PRIMARY KEY,
  tavily_calls INTEGER NOT NULL DEFAULT 0,
  tavily_credits INTEGER NOT NULL DEFAULT 0,
  deepseek_prompt_tokens INTEGER NOT NULL DEFAULT 0,
  deepseek_completion_tokens INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS search_cache (
  query_hash TEXT PRIMARY KEY,
  code TEXT NOT NULL,
  query TEXT NOT NULL,
  result_json TEXT NOT NULL,
  fetched_at TEXT NOT NULL,
  expires_at TEXT NOT NULL
);
"""


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


class Database:
    """Small SQLite repository (WAL, one process, one writer)."""

    def __init__(self, path: Path):
        self.path = Path(path)
        self._lock = threading.Lock()

    def connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(self.path, timeout=10)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA foreign_keys=ON")
        return conn

    def init(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with self._lock, closing(self.connect()) as conn:
            conn.executescript(SCHEMA)
            conn.commit()

    def insert_snapshot(self, doc: SnapshotDoc) -> None:
        doc.validate_contract()
        payload = doc.model_dump_json(by_alias=True)
        etag = hashlib.sha256(payload.encode("utf-8")).hexdigest()
        ai = doc.ai
        with self._lock, closing(self.connect()) as conn:
            conn.execute(
                """
                INSERT INTO snapshots
                (id, schema_version, as_of, generated_at, status, payload_json, etag, ai_model, ai_updated_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    doc.snapshot_id,
                    doc.schema_version,
                    doc.as_of.isoformat(),
                    doc.generated_at.isoformat(),
                    doc.status,
                    payload,
                    etag,
                    ai.model if ai else None,
                    ai.updated_at.isoformat() if ai else None,
                    utc_now_iso(),
                ),
            )
            conn.commit()

    def latest(self) -> sqlite3.Row | None:
        with closing(self.connect()) as conn:
            return conn.execute(
                "SELECT * FROM snapshots ORDER BY generated_at DESC, rowid DESC LIMIT 1"
            ).fetchone()

    def get(self, snapshot_id: str) -> sqlite3.Row | None:
        with closing(self.connect()) as conn:
            return conn.execute("SELECT * FROM snapshots WHERE id = ?", (snapshot_id,)).fetchone()

    def history(self, limit: int = 30) -> list[sqlite3.Row]:
        with closing(self.connect()) as conn:
            return list(
                conn.execute(
                    "SELECT id, as_of, generated_at, status, etag FROM snapshots "
                    "ORDER BY generated_at DESC, rowid DESC LIMIT ?",
                    (max(1, min(limit, 100)),),
                ).fetchall()
            )

    def latest_doc(self) -> SnapshotDoc | None:
        row = self.latest()
        if row is None:
            return None
        return SnapshotDoc.model_validate_json(row["payload_json"])

    def next_snapshot_id(self, day: date) -> str:
        prefix = f"snap_{day.strftime('%Y%m%d')}_"
        with closing(self.connect()) as conn:
            rows = conn.execute(
                "SELECT id FROM snapshots WHERE id LIKE ?", (prefix + "%",)
            ).fetchall()
        return f"{prefix}{len(rows) + 1:02d}"

    def get_run(self, job_key: str) -> sqlite3.Row | None:
        with closing(self.connect()) as conn:
            return conn.execute("SELECT * FROM runs WHERE job_key = ?", (job_key,)).fetchone()

    def start_run(self, job_key: str) -> int:
        with self._lock, closing(self.connect()) as conn:
            cur = conn.execute(
                "INSERT INTO runs (job_key, started_at, status) VALUES (?, ?, 'running')",
                (job_key, utc_now_iso()),
            )
            conn.commit()
            return int(cur.lastrowid)

    def resume_run(self, job_key: str) -> int | None:
        """Return a run id for a new/failed run; None when already succeeded or still running."""
        row = self.get_run(job_key)
        if row is None:
            return self.start_run(job_key)
        if row["status"] in ("ok", "partial", "running"):
            return None
        with self._lock, closing(self.connect()) as conn:
            conn.execute(
                "UPDATE runs SET started_at=?, finished_at=NULL, status='running', snapshot_id=NULL, error_summary=NULL WHERE id=?",
                (utc_now_iso(), int(row["id"])),
            )
            conn.commit()
        return int(row["id"])

    def finish_run(
        self,
        run_id: int,
        status: str,
        snapshot_id: str | None = None,
        error_summary: str | None = None,
        stats: dict[str, Any] | None = None,
    ) -> None:
        with self._lock, closing(self.connect()) as conn:
            conn.execute(
                "UPDATE runs SET finished_at=?, status=?, snapshot_id=?, error_summary=?, stats_json=? WHERE id=?",
                (
                    utc_now_iso(),
                    status,
                    snapshot_id,
                    error_summary,
                    json.dumps(stats or {}, ensure_ascii=False),
                    run_id,
                ),
            )
            conn.commit()

    def latest_run(self) -> sqlite3.Row | None:
        with closing(self.connect()) as conn:
            return conn.execute(
                "SELECT * FROM runs ORDER BY started_at DESC, id DESC LIMIT 1"
            ).fetchone()

    def usage_today(self, day: date) -> dict[str, int]:
        with closing(self.connect()) as conn:
            row = conn.execute(
                "SELECT * FROM usage_daily WHERE day = ?", (day.isoformat(),)
            ).fetchone()
        if row is None:
            return {"tavily_calls": 0, "tavily_credits": 0}
        return {
            "tavily_calls": int(row["tavily_calls"]),
            "tavily_credits": int(row["tavily_credits"]),
        }

    def backup(self, dest: Path) -> Path:
        dest.parent.mkdir(parents=True, exist_ok=True)
        with closing(self.connect()) as conn:
            conn.execute("VACUUM INTO ?", (str(dest),))
        return dest
