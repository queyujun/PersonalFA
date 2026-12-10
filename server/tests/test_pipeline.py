from __future__ import annotations

from datetime import date

import httpx
import pytest

from app.pipeline.run import Pipeline, merge_sources
from app.sources.base import SourceResult
from app.domain.metric_codes import AUTO_CODES, METRICS, SEARCH_CODES
from app.domain.models import LayerNote, Metric, Provenance, SnapshotDoc
from app.store.db import Database

TODAY = date(2026, 12, 8)


def _metric(code: str, value: float, unit: str, method: str = "search") -> Metric:
    return Metric(
        value=value,
        unit=unit,
        as_of=TODAY,
        source="test",
        method=method,
        provenance=Provenance(
            kind="official" if method == "auto" else "search",
            url="https://example.com/x",
            retrieved_at="2026-12-08T00:00:00+00:00",
        ),
    )


def _manual_source() -> SourceResult:
    return SourceResult(
        id="fred",
        ok=True,
        metrics={
            "dgs10": _metric("dgs10", 5.01, "%", "auto"),
            "baa10y": _metric("baa10y", 1.56, "%", "auto"),
            "hy_oas": _metric("hy_oas", 3.55, "%", "auto"),
            "ig_oas": _metric("ig_oas", 0.94, "%", "auto"),
        },
    )


# ---- merge_sources ----


def test_deterministic_source_beats_search_result() -> None:
    """同一天里确定性源优先于搜索结果。"""
    source = SourceResult(
        id="fred", ok=True,
        metrics={"dgs10": _metric("dgs10", 5.01, "%", "auto")},
    )
    searched = {"dgs10": _metric("dgs10", 9.99, "%")}
    merged, _, _, _, _ = merge_sources([source], None, TODAY, searched)
    assert merged["dgs10"].value == pytest.approx(5.01)
    assert merged["dgs10"].method == "auto"


def test_search_result_used_when_source_missing() -> None:
    searched = {"coreweave_ytm": _metric("coreweave_ytm", 15.8, "%")}
    merged, _, warnings, _, _ = merge_sources([], None, TODAY, searched)
    assert merged["coreweave_ytm"].value == pytest.approx(15.8)
    assert "missing:coreweave_ytm" not in warnings


def test_previous_value_is_carried_and_marked_stale() -> None:
    old = _metric("coreweave_ytm", 15.8, "%")
    old = old.model_copy(update={"as_of": date(2026, 6, 1)})
    previous = SnapshotDoc(
        snapshot_id="snap_old", as_of=date(2026, 6, 1),
        generated_at="2026-06-01T00:00:00+00:00", status="partial",
        metrics={"coreweave_ytm": old},
    )
    merged, _, warnings, _, _ = merge_sources([], previous, TODAY)
    assert merged["coreweave_ytm"].stale is True
    assert "stale:coreweave_ytm" in warnings


def test_missing_everywhere_produces_warning_not_null() -> None:
    merged, _, warnings, _, fresh = merge_sources([], None, TODAY)
    assert fresh == 0
    # 契约：缺失就省略，绝不输出 null。
    assert "coreweave_ytm" not in merged
    assert "missing:coreweave_ytm" in warnings


# ---- Pipeline._store_evidence ----


def test_evidence_is_linked_to_snapshot(db: Database) -> None:
    doc = SnapshotDoc(
        snapshot_id="snap_20261208_01",
        as_of=TODAY,
        generated_at="2026-12-08T00:00:00+00:00",
        status="partial",
        metrics={"coreweave_ytm": _metric("coreweave_ytm", 15.8, "%")},
        layers={
            "commercialization": LayerNote(summary="c"),
            "financing": LayerNote(summary="f"),
            "token": LayerNote(summary="t"),
            "power": LayerNote(summary="p"),
        },
    )
    db.insert_snapshot(doc)
    db.insert_evidence(
        snapshot_id=doc.snapshot_id,
        code="coreweave_ytm",
        kind="search",
        url="https://example.com/x",
        title="t",
        retrieved_at="2026-12-08T00:00:00+00:00",
        quote="yield to maturity of about 15.8%",
        confidence=0.62,
    )
    rows = db.evidence_for(doc.snapshot_id)
    assert len(rows) == 1
    assert rows[0]["code"] == "coreweave_ytm"
    assert rows[0]["quote"].startswith("yield to maturity")


def test_evidence_prune_keeps_recent(db: Database) -> None:
    old = SnapshotDoc(
        snapshot_id="snap_old", as_of=date(2020, 1, 1),
        generated_at="2020-01-01T00:00:00+00:00", status="partial",
        metrics={"dgs10": _metric("dgs10", 1.0, "%", "auto")},
    )
    db.insert_snapshot(old)
    db.insert_evidence("snap_old", "dgs10", "official", "https://x.example/a", None,
                       "2020-01-01T00:00:00+00:00", None, 1.0)
    assert db.prune_evidence(keep_days=400) == 1
    assert db.evidence_for("snap_old") == []


@pytest.fixture()
def db(tmp_path) -> Database:
    database = Database(tmp_path / "capex.db")
    database.init()
    return database


# ---- Pipeline 在无 key 时的行为 ----


@pytest.mark.asyncio
async def test_pipeline_without_keys_still_writes_auto_snapshot(db: Database, monkeypatch) -> None:
    """没有 Tavily/DeepSeek key 时，行为必须与 Phase 1 完全一致。"""
    from app.config import Settings

    settings = Settings(
        data_dir=db.path.parent,
        database_path=str(db.path),
        search_backend="disabled",  # 测试不触网
        tavily_api_key="",
        deepseek_api_key="",
    )

    async def fake_official(_settings, _previous=None):
        return [_manual_source()]

    monkeypatch.setattr("app.pipeline.run.fetch_official", fake_official)
    result = await Pipeline(settings, db).run(dry_run=False)

    assert result.doc is not None
    assert result.doc.status == "partial"  # 缺 5 个腾讯/OpenRouter 指标
    assert result.search is not None
    assert result.search.calls == 0
    latest = db.latest_doc()
    assert latest is not None and latest.snapshot_id == result.doc.snapshot_id


@pytest.mark.asyncio
async def test_pipeline_records_usage_and_evidence(db: Database, monkeypatch) -> None:
    """有 key 时：搜索成功 → metric 进快照、evidence 落库、用量记账。"""
    from app.config import Settings
    from app.pipeline.search import SearchRun, TaskResult
    from app.sources.tavily import SearchHit

    settings = Settings(
        data_dir=db.path.parent,
        database_path=str(db.path),
        search_backend="disabled",
        tavily_api_key="tvly-x",
        deepseek_api_key="sk-x",
    )

    async def fake_official(_settings, _previous=None):
        return [_manual_source()]

    metric = _metric("coreweave_ytm", 15.8, "%")
    evidence = SearchHit("t", "https://example.com/x", "CoreWeave 2031 notes yielded 15.8%")

    async def fake_search(self, http, previous, today, dry_run):
        from app.pipeline.search import TaskResult as TR

        run = SearchRun(metrics={"coreweave_ytm": metric}, credits=1, calls=1)
        run.task_results.append(TR("coreweave_ytm", "filled", evidence=[evidence]))
        return run

    async def fake_layers(self, http, today, metrics, warnings, previous, search_run, dry_run):
        return {}, None

    monkeypatch.setattr("app.pipeline.run.fetch_official", fake_official)
    monkeypatch.setattr("app.pipeline.run.Pipeline._run_search_stage", fake_search)
    monkeypatch.setattr("app.pipeline.run.Pipeline._run_layers_stage", fake_layers)

    result = await Pipeline(settings, db).run(dry_run=False)

    assert result.doc is not None
    assert result.doc.metrics["coreweave_ytm"].value == pytest.approx(15.8)
    rows = db.evidence_for(result.doc.snapshot_id)
    assert len(rows) == 1
    assert rows[0]["url"] == "https://example.com/x"


# ---- 快照状态语义：不能因为「旧值还在」就报 ok ----


def _full_doc() -> SnapshotDoc:
    """上一份快照：所有 code 都在，且 as_of 是今天（因此不会被标 stale）。"""
    metrics = {}
    for code in (*AUTO_CODES, *SEARCH_CODES):
        spec = METRICS[code]
        metrics[code] = Metric(
            value=max(spec.min_value, 1.0),
            unit=spec.unit,
            as_of=TODAY,
            source="fixture",
            method="auto",
            provenance=Provenance(
                kind="official", url="https://example.com/x",
                retrieved_at="2026-12-08T00:00:00+00:00",
            ),
        )
    return SnapshotDoc(
        snapshot_id="snap_prev", as_of=TODAY,
        generated_at="2026-12-08T00:00:00+00:00", status="ok", metrics=metrics,
    )


async def _run_with(monkeypatch, db, sources):
    from app.config import Settings

    settings = Settings(
        data_dir=db.path.parent,
        database_path=str(db.path),
        search_backend="disabled",
        tavily_api_key="",
        deepseek_api_key="",
    )

    async def fake_official(_settings, _previous=None):
        return sources

    monkeypatch.setattr("app.pipeline.run.fetch_official", fake_official)
    return await Pipeline(settings, db).run(dry_run=False)


@pytest.mark.asyncio
async def test_status_is_failed_when_no_source_delivers(db: Database, monkeypatch) -> None:
    """所有源全挂、但上一份快照仍能填满 metrics 时，状态必须是 failed 而不是 ok。"""
    db.insert_snapshot(_full_doc())
    failed = SourceResult(id="fred", ok=False, metrics={}, error="fred_http_error:X:ConnectError")

    result = await _run_with(monkeypatch, db, [failed])

    assert result.doc is not None
    assert result.doc.status == "failed"
    # 旧值仍保留，且被标为陈旧/不陈旧都行——但不能凭空消失
    assert "dgs10" in result.doc.metrics


@pytest.mark.asyncio
async def test_status_is_partial_when_a_source_fails_but_others_work(db: Database, monkeypatch) -> None:
    db.insert_snapshot(_full_doc())
    good = SourceResult(id="fred", ok=True, metrics={"dgs10": _metric("dgs10", 5.01, "%", "auto")})
    bad = SourceResult(id="eia", ok=False, metrics={}, error="eia_schema_drift:Nameplate Capacity (MW)")

    result = await _run_with(monkeypatch, db, [good, bad])

    assert result.doc is not None
    assert result.doc.status == "partial"


@pytest.mark.asyncio
async def test_status_is_ok_when_everything_is_fresh(db: Database, monkeypatch) -> None:
    db.insert_snapshot(_full_doc())
    good = SourceResult(id="fred", ok=True, metrics={"dgs10": _metric("dgs10", 5.01, "%", "auto")})

    result = await _run_with(monkeypatch, db, [good])

    assert result.doc is not None
    assert result.doc.status == "ok"


# ---- 陈旧判据：按周期 + 发布滞后，而不是固定天数 ----


def _doc_with(code: str, as_of: date) -> SnapshotDoc:
    spec = METRICS[code]
    return SnapshotDoc(
        snapshot_id="snap_prev",
        as_of=as_of,
        generated_at="2026-01-01T00:00:00+00:00",
        status="ok",
        metrics={
            code: Metric(
                value=max(spec.min_value, 1.0),
                unit=spec.unit,
                as_of=as_of,
                source="fixture",
                method="auto",
                provenance=Provenance(
                    kind="official", url="https://example.com/x",
                    retrieved_at="2026-01-01T00:00:00+00:00",
                ),
            )
        },
    )


def test_annual_metric_is_not_stale_between_auctions() -> None:
    """PJM 是年度拍卖：距上次约 300 天（不足一个周期+滞后）依然是可接受的最新一期。"""
    merged, _, warnings, _, _ = merge_sources([], _doc_with("pjm_capacity_price", date(2026, 2, 11)), TODAY)
    assert merged["pjm_capacity_price"].stale is False
    assert "stale:pjm_capacity_price" not in warnings


def test_annual_metric_becomes_stale_past_one_cycle_plus_lag() -> None:
    merged, _, warnings, _, _ = merge_sources([], _doc_with("pjm_capacity_price", date(2024, 6, 1)), TODAY)
    assert merged["pjm_capacity_price"].stale is True
    assert "stale:pjm_capacity_price" in warnings


def test_monthly_metric_tolerates_publication_lag() -> None:
    """EIA 月度数据滞后约两个月：10 月的数据在 12 月仍算最新。"""
    merged, _, _, _, _ = merge_sources([], _doc_with("eia_monthly_additions", date(2026, 10, 31)), TODAY)
    assert merged["eia_monthly_additions"].stale is False


def test_monthly_metric_is_stale_after_a_missed_period() -> None:
    merged, _, warnings, _, _ = merge_sources([], _doc_with("eia_monthly_additions", date(2026, 6, 30)), TODAY)
    assert merged["eia_monthly_additions"].stale is True
    assert "stale:eia_monthly_additions" in warnings


def test_quarterly_metric_is_stale_when_a_quarter_is_missing() -> None:
    """GEV backlog 停在 Q2 而 Q3 已发布时，必须报陈旧。"""
    merged, _, warnings, _, _ = merge_sources([], _doc_with("gev_backlog", date(2026, 6, 30)), TODAY)
    assert merged["gev_backlog"].stale is True
    assert "stale:gev_backlog" in warnings


def test_daily_metric_still_goes_stale_quickly() -> None:
    merged, _, warnings, _, _ = merge_sources([], _doc_with("dgs10", date(2026, 11, 20)), TODAY)
    assert merged["dgs10"].stale is True
    assert "stale:dgs10" in warnings
