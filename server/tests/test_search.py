from __future__ import annotations

from dataclasses import dataclass
from datetime import date

import httpx
import pytest

from app.ai.deepseek import DeepSeekClient
from app.ai.extract import Evidence
from app.domain.metric_codes import METRICS
from app.domain.models import SnapshotDoc
from app.pipeline.plan import MAX_SEARCHES_PER_RUN, SearchTask, plan_searches
from app.pipeline.search import run_searches
from app.sources.tavily import SearchHit, SearchOutcome, TavilyBudget, TavilyClient
from app.store.db import Database

TODAY = date(2026, 12, 8)


@dataclass
class FakeSettings:
    tavily_api_key: str = "tvly-test"
    deepseek_api_key: str = "sk-test"
    has_search: bool = True
    tavily_daily_cap: int = 15
    tavily_monthly_cap: int = 450
    http_timeout_seconds: float = 5.0
    source_user_agent: str = "test"


class FakeTavily:
    def __init__(self, outcomes: dict[str, SearchOutcome]):
        self.outcomes = outcomes
        self.calls: list[str] = []

    async def search(self, client, today, query, code, **kwargs) -> SearchOutcome:
        self.calls.append(code)
        return self.outcomes.get(code, SearchOutcome(hits=[], credits=1, error="no_stub"))


class FakeDeepSeek:
    def __init__(self, texts: dict[str, str]):
        self.texts = texts
        self.calls: list[str] = []
        self.last_prompt = ""

    async def complete_json(self, client, system, user, **kwargs):
        from app.ai.deepseek import AiReply

        self.last_prompt = user
        for key, text in self.texts.items():
            if key in user:
                self.calls.append(key)
                return AiReply(text=text, model="deepseek-chat", prompt_tokens=10, completion_tokens=5)
        self.calls.append("?")
        return AiReply(text="", model="deepseek-chat", error="no_stub")


@pytest.fixture()
def db(tmp_path) -> Database:
    database = Database(tmp_path / "capex.db")
    database.init()
    return database


def _task(code: str) -> SearchTask:
    return SearchTask(code=code, spec=METRICS[code], reason="missing")


def _doc(metrics=None, as_of=TODAY) -> SnapshotDoc:
    return SnapshotDoc(
        snapshot_id="snap_x",
        as_of=as_of,
        generated_at=f"{as_of.isoformat()}T00:00:00+00:00",
        status="ok",
        metrics=metrics or {},
    )


# ---- 搜索规划 ----


def test_plan_prefers_missing_over_stale(db: Database) -> None:
    tasks = plan_searches(None, db, TODAY)
    assert tasks, "missing previous doc should still produce tasks"
    assert all(t.reason == "missing" for t in tasks)
    assert len(tasks) <= MAX_SEARCHES_PER_RUN


def test_plan_respects_priority_order(db: Database) -> None:
    tasks = plan_searches(None, db, TODAY)
    codes = [t.code for t in tasks]
    # coreweave_ytm 是最高优先级，必须排第一。
    assert codes[0] == "coreweave_ytm"


def test_plan_skips_fresh_fields(db: Database) -> None:
    from app.domain.models import Metric, Provenance

    fresh = {
        code: Metric(
            value=10.0,
            unit=METRICS[code].unit,
            as_of=TODAY,
            source="test",
            method="search",
            provenance=Provenance(kind="search", url="https://x.example/a", retrieved_at="2026-12-08T00:00:00+00:00"),
        )
        for code in ("coreweave_ytm", "gev_backlog")
    }
    tasks = plan_searches(_doc(fresh, TODAY), db, TODAY)
    codes = {t.code for t in tasks}
    assert "coreweave_ytm" not in codes
    assert "gev_backlog" not in codes


def test_plan_respects_minimum_interval(db: Database) -> None:
    # 刚搜过 coreweave_ytm（间隔 3 天），今天不应再搜。
    db.mark_searched("coreweave_ytm")
    tasks = plan_searches(None, db, TODAY)
    assert "coreweave_ytm" not in {t.code for t in tasks}


def test_plan_never_exceeds_run_limit(db: Database) -> None:
    tasks = plan_searches(None, db, TODAY, limit=100)
    assert len(tasks) <= MAX_SEARCHES_PER_RUN


# ---- 搜索执行 ----


@pytest.mark.asyncio
async def test_filled_metric_carries_provenance_and_capped_confidence(db: Database) -> None:
    evidence_text = "CoreWeave's 9.0% notes due 2031 traded at a yield to maturity of about 15.8%."
    tavily = FakeTavily({
        "coreweave_ytm": SearchOutcome(
            hits=[SearchHit("CoreWeave bond", "https://example.com/cw", evidence_text)],
            credits=1,
        )
    })
    deepseek = FakeDeepSeek({
        "coreweave_ytm": '{"found":true,"value":15.8,"unit":"%","asOf":"2026-11-28",'
        '"sourceUrl":"https://example.com/cw",'
        '"quote":"9.0% notes due 2031 traded at a yield to maturity of about 15.8%",'
        '"confidence":0.95,"reason":"2031 notes"}',
    })
    settings = FakeSettings()

    async with httpx.AsyncClient() as http:
        run = await run_searches(
            [_task("coreweave_ytm")], today=TODAY, settings=settings, http=http,
            search_client=tavily, deepseek=deepseek,  # type: ignore[arg-type]
        )

    assert run.ok
    metric = run.metrics["coreweave_ytm"]
    assert metric.value == pytest.approx(15.8)
    assert metric.method == "search"
    assert metric.provenance is not None
    assert metric.provenance.url == "https://example.com/cw"
    assert metric.confidence is not None and metric.confidence <= 0.8
    assert run.task_results[0].status == "filled"


@pytest.mark.asyncio
async def test_fabricated_quote_is_dropped_end_to_end(db: Database) -> None:
    """模型给的 quote 在证据里找不到 → 该 code 不产出 metric。"""
    tavily = FakeTavily({
        "coreweave_ytm": SearchOutcome(
            hits=[SearchHit("t", "https://example.com/cw", "Nothing about bonds here at all.")],
            credits=1,
        )
    })
    deepseek = FakeDeepSeek({
        "coreweave_ytm": '{"found":true,"value":15.8,"unit":"%","asOf":"2026-11-28",'
        '"sourceUrl":"https://example.com/cw",'
        '"quote":"CoreWeave 2031 notes yielded 15.8% in trading","confidence":0.9}',
    })

    async with httpx.AsyncClient() as http:
        run = await run_searches(
            [_task("coreweave_ytm")], today=TODAY, settings=FakeSettings(), http=http,
            search_client=tavily, deepseek=deepseek,  # type: ignore[arg-type]
        )

    assert "coreweave_ytm" not in run.metrics
    assert run.task_results[0].status == "rejected"
    assert run.task_results[0].reason == "quote_not_in_evidence"


@pytest.mark.asyncio
async def test_quote_must_match_declared_source(db: Database) -> None:
    """引文来自 E2、却声明出处是 E1 → 拒绝。"""
    tavily = FakeTavily({
        "coreweave_ytm": SearchOutcome(
            hits=[
                SearchHit("cw", "https://example.com/cw", "CoreWeave 2031 notes traded sideways."),
                SearchHit(
                    "other",
                    "https://example.com/other",
                    "Elsewhere the 2031 bonds yielded 15.8% to maturity, per the reporter.",
                ),
            ],
            credits=1,
        )
    })
    deepseek = FakeDeepSeek({
        "coreweave_ytm": '{"found":true,"value":15.8,"unit":"%","asOf":"2026-11-28",'
        '"sourceUrl":"https://example.com/cw",'
        '"quote":"2031 bonds yielded 15.8% to maturity","confidence":0.9}',
    })

    async with httpx.AsyncClient() as http:
        run = await run_searches(
            [_task("coreweave_ytm")], today=TODAY, settings=FakeSettings(), http=http,
            search_client=tavily, deepseek=deepseek,  # type: ignore[arg-type]
        )

    assert "coreweave_ytm" not in run.metrics
    assert run.task_results[0].reason == "quote_not_in_evidence"


@pytest.mark.asyncio
async def test_quota_exhaustion_stops_remaining_tasks(db: Database) -> None:
    tavily = FakeTavily({
        "coreweave_ytm": SearchOutcome(hits=[], credits=0, error="quota"),
    })

    async with httpx.AsyncClient() as http:
        run = await run_searches(
            [_task("coreweave_ytm"), _task("gev_backlog")],
            today=TODAY, settings=FakeSettings(), http=http,
            search_client=tavily, deepseek=FakeDeepSeek({}),  # type: ignore[arg-type]
        )

    assert "quota:coreweave_ytm" in run.errors
    # 额度用尽后不再尝试第二个字段。
    assert tavily.calls == ["coreweave_ytm"]
    assert not run.ok


@pytest.mark.asyncio
async def test_one_failure_does_not_block_others(db: Database) -> None:
    text = "GE Vernova backlog reached $123.4 billion in the quarter."
    tavily = FakeTavily({
        "coreweave_ytm": SearchOutcome(hits=[], credits=1, error="timeout"),
        "gev_backlog": SearchOutcome(
            hits=[SearchHit("GEV", "https://example.com/gev", text)], credits=1
        ),
    })
    deepseek = FakeDeepSeek({
        "gev_backlog": '{"found":true,"value":123.4,"unit":"$B","asOf":"2026-09-30",'
        '"sourceUrl":"https://example.com/gev","quote":"backlog reached $123.4 billion","confidence":0.7}',
    })

    async with httpx.AsyncClient() as http:
        run = await run_searches(
            [_task("coreweave_ytm"), _task("gev_backlog")],
            today=TODAY, settings=FakeSettings(), http=http,
            search_client=tavily, deepseek=deepseek,  # type: ignore[arg-type]
        )

    assert "gev_backlog" in run.metrics
    statuses = {r.code: r.status for r in run.task_results}
    assert statuses["coreweave_ytm"] == "search_failed"
    assert statuses["gev_backlog"] == "filled"
    assert not run.ok  # 仍有错误记录，但不影响可用结果


@pytest.mark.asyncio
async def test_no_key_means_no_search(db: Database) -> None:
    tavily = FakeTavily({})
    async with httpx.AsyncClient() as http:
        run = await run_searches(
            [_task("coreweave_ytm")], today=TODAY,
            settings=FakeSettings(has_search=False), http=http,
            search_client=tavily, deepseek=FakeDeepSeek({}),  # type: ignore[arg-type]
        )
    assert run.errors == ["search_unavailable"]
    assert tavily.calls == []


# ---- 真实 Tavily 客户端的额度门闩 ----


@pytest.mark.asyncio
async def test_tavily_client_refuses_when_daily_cap_reached(db: Database) -> None:
    settings = FakeSettings(tavily_daily_cap=1)
    budget = TavilyBudget(settings, db)  # type: ignore[arg-type]
    client = TavilyClient(settings, db, budget)  # type: ignore[arg-type]
    assert budget.reserve(TODAY, 1) is True
    assert budget.reserve(TODAY, 1) is False


def test_tavily_cached_hits_parse() -> None:
    from app.sources.tavily import _parse_hits

    raw = '[{"title":"a","url":"https://x.example/1","content":"body","score":0.5}]'
    hits = _parse_hits(raw)
    assert hits is not None and hits[0].url == "https://x.example/1"


def test_tavily_drops_non_https_hits() -> None:
    from app.sources.tavily import _parse_hits_from_body

    hits = _parse_hits_from_body({"results": [
        {"title": "ok", "url": "https://x.example/1", "content": "c"},
        {"title": "bad", "url": "http://x.example/2", "content": "c"},
    ]})
    assert hits is not None
    assert [h.url for h in hits] == ["https://x.example/1"]
