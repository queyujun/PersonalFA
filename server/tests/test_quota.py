from __future__ import annotations

from datetime import date, datetime, timezone

import pytest

from app.store.db import Database

TODAY = date(2026, 12, 8)


@pytest.fixture()
def db(tmp_path) -> Database:
    database = Database(tmp_path / "capex.db")
    database.init()
    return database


def test_reserve_within_cap_succeeds(db: Database) -> None:
    assert db.try_reserve_search(TODAY, 1, daily_cap=3) is True
    assert db.try_reserve_search(TODAY, 1, daily_cap=3) is True
    assert db.try_reserve_search(TODAY, 1, daily_cap=3) is True


def test_reserve_beyond_daily_cap_is_refused(db: Database) -> None:
    for _ in range(3):
        assert db.try_reserve_search(TODAY, 1, daily_cap=3) is True
    assert db.try_reserve_search(TODAY, 1, daily_cap=3) is False
    # 被拒的那次不能记账。
    assert db.usage_today(TODAY)["tavily_credits"] == 3


def test_advanced_search_cost_counts_as_two(db: Database) -> None:
    assert db.try_reserve_search(TODAY, 2, daily_cap=3) is True
    # 剩 1 个额度，2 credits 的请求必须被拒（不能只扣一部分）。
    assert db.try_reserve_search(TODAY, 2, daily_cap=3) is False


def test_reserve_rejects_zero_or_negative_cost(db: Database) -> None:
    assert db.try_reserve_search(TODAY, 0, daily_cap=3) is False
    assert db.try_reserve_search(TODAY, -1, daily_cap=3) is False


def test_monthly_credits_sum_only_current_month(db: Database) -> None:
    db.try_reserve_search(date(2026, 11, 30), 2, daily_cap=100)
    db.try_reserve_search(TODAY, 1, daily_cap=100)
    db.try_reserve_search(TODAY, 1, daily_cap=100)
    assert db.monthly_search_credits(TODAY) == 2


def test_record_search_usage_adds_actual_credits(db: Database) -> None:
    db.try_reserve_search(TODAY, 1, daily_cap=10)
    db.record_search_usage(TODAY, 1)  # Tavily 回报实际用了 2，补 1
    usage = db.usage_today(TODAY)
    assert usage["tavily_credits"] == 2
    assert usage["tavily_calls"] == 1


def test_deepseek_usage_accumulates(db: Database) -> None:
    db.record_deepseek_usage(TODAY, 100, 50)
    db.record_deepseek_usage(TODAY, 20, 10)
    summary = db.usage_summary(TODAY)
    assert summary["deepseek_prompt_tokens"] == 120
    assert summary["deepseek_completion_tokens"] == 60


def test_cache_roundtrip_and_expiry(db: Database) -> None:
    payload = '[{"title":"t","url":"https://x.example/a","content":"c","score":0.9}]'
    future = "2999-01-01T00:00:00+00:00"
    db.cache_put("h1", "coreweave_ytm", "q", payload, future)
    assert db.cache_get("h1") == payload

    db.cache_put("h2", "coreweave_ytm", "q2", payload, "2000-01-01T00:00:00+00:00")
    assert db.cache_get("h2") is None


def test_cache_prune_removes_expired_only(db: Database) -> None:
    db.cache_put("live", "c", "q", "[]", "2999-01-01T00:00:00+00:00")
    db.cache_put("dead", "c", "q", "[]", "2000-01-01T00:00:00+00:00")
    assert db.cache_prune() == 1
    assert db.cache_get("live") == "[]"


def test_search_state_tracks_last_run(db: Database) -> None:
    assert db.last_search_at("coreweave_ytm") is None
    db.mark_searched("coreweave_ytm", 15.8, "2026-11-28")
    first = db.last_search_at("coreweave_ytm")
    assert first is not None

    db.mark_searched("coreweave_ytm")
    assert db.last_search_at("coreweave_ytm") is not None
    # 二次调用未给值，不能把上一次的 last_value 抹掉。
    with db.connect() as conn:
        row = conn.execute(
            "SELECT last_value, last_as_of FROM search_state WHERE code='coreweave_ytm'"
        ).fetchone()
    assert row["last_value"] == pytest.approx(15.8)
    assert row["last_as_of"] == "2026-11-28"
