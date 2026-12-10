from __future__ import annotations

from datetime import date, datetime, timezone

from app.domain.models import Metric, Provenance, SnapshotDoc
from app.pipeline.run import merge_sources
from app.sources.base import SourceResult


def _metric(code: str, value: float, as_of: date, method: str = "auto") -> Metric:
    return Metric(
        value=value,
        unit="%",
        as_of=as_of,
        source=f"fixture {code}",
        method=method,  # type: ignore[arg-type]
        provenance=Provenance(kind="official", url="https://example.com/source", retrieved_at=datetime.now(timezone.utc)),
    )


def _doc(metrics: dict[str, Metric], layers: dict | None = None) -> SnapshotDoc:
    return SnapshotDoc(
        snapshot_id="snap_20261207_01",
        as_of=date(2026, 12, 7),
        generated_at=datetime.now(timezone.utc),
        status="partial",
        metrics=metrics,
        layers=layers or {},
    )


def test_fresh_source_replaces_previous() -> None:
    previous = _doc({"dgs10": _metric("dgs10", 4.90, date(2026, 12, 5))})
    source = SourceResult("fred", True, {"dgs10": _metric("dgs10", 5.07, date(2026, 12, 7))})
    merged, _, warnings, _, _ = merge_sources([source], previous, date(2026, 12, 7))
    assert merged["dgs10"].value == 5.07
    assert merged["dgs10"].stale is False
    assert "stale:dgs10" not in warnings


def test_missing_source_keeps_last_good_and_marks_stale() -> None:
    previous = _doc({"dgs10": _metric("dgs10", 4.90, date(2026, 12, 1))})
    merged, _, warnings, _, _ = merge_sources([], previous, date(2026, 12, 7))
    assert merged["dgs10"].value == 4.90
    assert merged["dgs10"].stale is True
    assert "stale:dgs10" in warnings


def test_search_field_kept_from_previous() -> None:
    previous = _doc({"coreweave_ytm": _metric("coreweave_ytm", 15.8, date(2026, 11, 28), method="search")})
    merged, _, _, _, _ = merge_sources([], previous, date(2026, 12, 7))
    assert merged["coreweave_ytm"].value == 15.8
    assert merged["coreweave_ytm"].method == "search"
