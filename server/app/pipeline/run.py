from __future__ import annotations

from dataclasses import dataclass, field
from datetime import date, datetime, timezone

from app.config import Settings
from app.domain.metric_codes import AUTO_CODES, METRICS, SEARCH_CODES
from app.domain.models import Metric, SnapshotDoc, SourceStatus
from app.sources.base import SourceResult
from app.sources.official import fetch_official
from app.store.db import Database


@dataclass(frozen=True)
class PipelineResult:
    doc: SnapshotDoc | None
    stored: bool = False
    skipped: bool = False
    error: str | None = None
    run_id: int | None = None


def merge_sources(
    sources: list[SourceResult],
    previous: SnapshotDoc | None,
    today: date,
) -> tuple[dict[str, Metric], dict, list[str], list[SourceStatus]]:
    fetched: dict[str, Metric] = {}
    for source in sources:
        fetched.update(source.metrics)
    previous_metrics = previous.metrics if previous else {}
    merged: dict[str, Metric] = {}
    warnings: list[str] = []

    for code in (*AUTO_CODES, *SEARCH_CODES):
        spec = METRICS[code]
        candidate = fetched.get(code)
        if candidate is not None:
            merged[code] = candidate.model_copy(update={"stale": False})
            continue
        old = previous_metrics.get(code)
        if old is not None:
            stale = (today - old.as_of).days > spec.freshness_days
            merged[code] = old.model_copy(update={"stale": stale})
            if stale:
                warnings.append(f"stale:{code}")
            continue
        warnings.append(f"missing:{code}")

    layers = previous.layers if previous else {}
    source_status = [
        SourceStatus(
            id=s.id,
            ok=s.ok,
            metrics=len(s.metrics),
            latency_ms=s.latency_ms,
            error=s.error,
        )
        for s in sources
    ]
    return merged, layers, warnings, source_status


class Pipeline:
    def __init__(self, settings: Settings, db: Database):
        self.settings = settings
        self.db = db

    async def run(self, force: bool = False, dry_run: bool = False) -> PipelineResult:
        now = datetime.now(timezone.utc)
        today = now.date()
        job_key = f"daily:{today.isoformat()}"
        run_id: int | None = None
        if not dry_run:
            run_id = self.db.resume_run(job_key)
            if run_id is None and not force:
                return PipelineResult(doc=None, skipped=True)
            if run_id is None:
                # Force a second run on a day that already succeeded: unique key requires a suffix.
                run_id = self.db.start_run(f"{job_key}:force:{now.strftime('%H%M%S')}")

        try:
            previous = self.db.latest_doc()
            sources = await fetch_official(self.settings)
            metrics, layers, warnings, source_status = merge_sources(sources, previous, today)
            if not metrics:
                if run_id is not None:
                    self.db.finish_run(run_id, "failed", error_summary="all sources failed")
                return PipelineResult(doc=None, error="all sources failed", run_id=run_id)

            status = "ok" if all(s.ok for s in sources) and all(
                code in metrics for code in AUTO_CODES
            ) else "partial"
            doc = SnapshotDoc(
                snapshot_id=self.db.next_snapshot_id(today),
                as_of=today,
                generated_at=now,
                status=status,
                metrics=metrics,
                layers=layers,
                warnings=warnings,
                sources=source_status,
            )
            doc.validate_contract()
            stored = False
            if not dry_run:
                self.db.insert_snapshot(doc)
                stored = True
                if run_id is not None:
                    self.db.finish_run(
                        run_id,
                        status,
                        snapshot_id=doc.snapshot_id,
                        stats={"metrics": len(metrics), "warnings": len(warnings)},
                    )
            return PipelineResult(doc=doc, stored=stored, run_id=run_id)
        except Exception as exc:  # noqa: BLE001 - run row must capture any failure
            if run_id is not None:
                self.db.finish_run(run_id, "failed", error_summary=type(exc).__name__)
            return PipelineResult(doc=None, error=type(exc).__name__, run_id=run_id)
