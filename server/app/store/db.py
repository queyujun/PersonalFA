from __future__ import annotations

import hashlib
import json
import sqlite3
import threading
from contextlib import closing
from datetime import date, datetime, timedelta, timezone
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
CREATE INDEX IF NOT EXISTS idx_search_cache_expires ON search_cache(expires_at);

CREATE TABLE IF NOT EXISTS evidence (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  snapshot_id TEXT NOT NULL,
  code TEXT NOT NULL,
  kind TEXT NOT NULL,
  url TEXT NOT NULL,
  title TEXT,
  retrieved_at TEXT NOT NULL,
  quote TEXT,
  confidence REAL,
  FOREIGN KEY (snapshot_id) REFERENCES snapshots(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_evidence_snapshot ON evidence(snapshot_id);
CREATE INDEX IF NOT EXISTS idx_evidence_code ON evidence(code);

CREATE TABLE IF NOT EXISTS search_state (
  code TEXT PRIMARY KEY,
  last_searched_at TEXT NOT NULL,
  last_value REAL,
  last_as_of TEXT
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

    # ---- Tavily 配额 ----

    def try_reserve_search(self, day: date, cost: int, daily_cap: int) -> bool:
        """原子占用一次搜索额度；额度不足返回 False，绝不超发。

        用一条 UPSERT 完成「插入或累加，且只在未超限时生效」：
        并发两个 run 同时进来时，SQLite 的行锁保证只有一个能通过 `used + cost <= cap`。
        """
        if cost <= 0:
            return False
        with self._lock, closing(self.connect()) as conn:
            cur = conn.execute(
                """
                INSERT INTO usage_daily (day, tavily_calls, tavily_credits)
                VALUES (?, 1, ?)
                ON CONFLICT(day) DO UPDATE SET
                  tavily_calls = tavily_calls + 1,
                  tavily_credits = tavily_credits + excluded.tavily_credits
                WHERE usage_daily.tavily_credits + excluded.tavily_credits <= ?
                """,
                (day.isoformat(), cost, daily_cap),
            )
            conn.commit()
            return cur.rowcount > 0

    def monthly_search_credits(self, day: date) -> int:
        """当月（按 day 所在月份）已用额度，用于月上限。"""
        prefix = day.strftime("%Y-%m")
        with closing(self.connect()) as conn:
            row = conn.execute(
                "SELECT COALESCE(SUM(tavily_credits), 0) AS used FROM usage_daily WHERE day LIKE ?",
                (prefix + "%",),
            ).fetchone()
        return int(row["used"]) if row else 0

    def record_search_usage(self, day: date, credits: int) -> None:
        """补记实际额度（Tavily 返回的 usage 可能与预估不同）。"""
        if credits <= 0:
            return
        with self._lock, closing(self.connect()) as conn:
            conn.execute(
                "UPDATE usage_daily SET tavily_credits = tavily_credits + ? WHERE day = ?",
                (credits, day.isoformat()),
            )
            conn.commit()

    def record_deepseek_usage(self, day: date, prompt_tokens: int, completion_tokens: int) -> None:
        with self._lock, closing(self.connect()) as conn:
            conn.execute(
                """
                INSERT INTO usage_daily (day, deepseek_prompt_tokens, deepseek_completion_tokens)
                VALUES (?, ?, ?)
                ON CONFLICT(day) DO UPDATE SET
                  deepseek_prompt_tokens = deepseek_prompt_tokens + excluded.deepseek_prompt_tokens,
                  deepseek_completion_tokens = deepseek_completion_tokens + excluded.deepseek_completion_tokens
                """,
                (day.isoformat(), max(0, prompt_tokens), max(0, completion_tokens)),
            )
            conn.commit()

    def usage_summary(self, day: date) -> dict[str, int]:
        with closing(self.connect()) as conn:
            row = conn.execute(
                "SELECT * FROM usage_daily WHERE day = ?", (day.isoformat(),)
            ).fetchone()
        if row is None:
            return {
                "tavily_calls": 0,
                "tavily_credits": 0,
                "deepseek_prompt_tokens": 0,
                "deepseek_completion_tokens": 0,
            }
        return {key: int(row[key]) for key in row.keys() if key != "day"}

    # ---- 搜索缓存 ----

    def cache_get(self, query_hash: str) -> str | None:
        with closing(self.connect()) as conn:
            row = conn.execute(
                "SELECT result_json FROM search_cache WHERE query_hash = ? AND expires_at > ?",
                (query_hash, utc_now_iso()),
            ).fetchone()
        return row["result_json"] if row else None

    def cache_put(self, query_hash: str, code: str, query: str, result_json: str, expires_at: str) -> None:
        with self._lock, closing(self.connect()) as conn:
            conn.execute(
                """
                INSERT INTO search_cache (query_hash, code, query, result_json, fetched_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT(query_hash) DO UPDATE SET
                  result_json = excluded.result_json,
                  fetched_at = excluded.fetched_at,
                  expires_at = excluded.expires_at
                """,
                (query_hash, code, query, result_json, utc_now_iso(), expires_at),
            )
            conn.commit()

    def cache_prune(self) -> int:
        with self._lock, closing(self.connect()) as conn:
            cur = conn.execute("DELETE FROM search_cache WHERE expires_at <= ?", (utc_now_iso(),))
            conn.commit()
            return cur.rowcount

    # ---- 搜索节奏控制 ----

    def last_search_at(self, code: str) -> str | None:
        with closing(self.connect()) as conn:
            row = conn.execute(
                "SELECT last_searched_at FROM search_state WHERE code = ?", (code,)
            ).fetchone()
        return row["last_searched_at"] if row else None

    def mark_searched(self, code: str, value: float | None = None, as_of: str | None = None) -> None:
        with self._lock, closing(self.connect()) as conn:
            conn.execute(
                """
                INSERT INTO search_state (code, last_searched_at, last_value, last_as_of)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(code) DO UPDATE SET
                  last_searched_at = excluded.last_searched_at,
                  last_value = COALESCE(excluded.last_value, search_state.last_value),
                  last_as_of = COALESCE(excluded.last_as_of, search_state.last_as_of)
                """,
                (code, utc_now_iso(), value, as_of),
            )
            conn.commit()

    # ---- 证据 ----

    def insert_evidence(
        self,
        snapshot_id: str,
        code: str,
        kind: str,
        url: str,
        title: str | None,
        retrieved_at: str,
        quote: str | None,
        confidence: float | None,
    ) -> None:
        with self._lock, closing(self.connect()) as conn:
            conn.execute(
                """
                INSERT INTO evidence (snapshot_id, code, kind, url, title, retrieved_at, quote, confidence)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (snapshot_id, code, kind, url, title, retrieved_at, quote, confidence),
            )
            conn.commit()

    def evidence_for(self, snapshot_id: str) -> list[sqlite3.Row]:
        with closing(self.connect()) as conn:
            return list(
                conn.execute(
                    "SELECT * FROM evidence WHERE snapshot_id = ? ORDER BY code, id",
                    (snapshot_id,),
                ).fetchall()
            )

    def prune_evidence(self, keep_days: int = 400) -> int:
        cutoff = (datetime.now(timezone.utc) - timedelta(days=keep_days)).isoformat(timespec="seconds")
        with self._lock, closing(self.connect()) as conn:
            cur = conn.execute(
                "DELETE FROM evidence WHERE snapshot_id IN "
                "(SELECT id FROM snapshots WHERE generated_at < ?)",
                (cutoff,),
            )
            conn.commit()
            return cur.rowcount

    def backup(self, dest: Path) -> Path:
        dest.parent.mkdir(parents=True, exist_ok=True)
        with closing(self.connect()) as conn:
            conn.execute("VACUUM INTO ?", (str(dest),))
        return dest
