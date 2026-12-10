from __future__ import annotations

from dataclasses import dataclass, field
from datetime import date, datetime, timezone

import httpx

from app.ai.deepseek import DeepSeekClient, parse_json
from app.ai.layers import (
    LAYERS_SYSTEM,
    LayerNote,
    build_layers_prompt,
    parse_layers,
)
from app.config import Settings
from app.domain.metric_codes import AUTO_CODES, METRICS, SEARCH_CODES
from app.domain.models import AiInfo, Metric, SnapshotDoc, SourceStatus
from app.pipeline.plan import DEFAULT_SEARCHES_PER_RUN, MAX_SEARCHES_PER_RUN, plan_searches
from app.pipeline.search import SearchRun, run_searches
from app.sources.base import SourceResult
from app.sources.official import fetch_official
from app.store.db import Database

PROMPT_VERSION = "layers-v1"


@dataclass(frozen=True)
class PipelineResult:
    doc: SnapshotDoc | None
    stored: bool = False
    skipped: bool = False
    error: str | None = None
    run_id: int | None = None
    search: SearchRun | None = None


def merge_sources(
    sources: list[SourceResult],
    previous: SnapshotDoc | None,
    today: date,
    searched: dict[str, Metric] | None = None,
) -> tuple[dict[str, Metric], dict, list[str], list[SourceStatus], int]:
    """确定性源 + 搜索结果 + last-good 合并。

    优先级：确定性源 > 当天搜索 > 上一份快照的旧值。
    """
    fetched: dict[str, Metric] = {}
    for source in sources:
        fetched.update(source.metrics)
    searched = searched or {}
    previous_metrics = previous.metrics if previous else {}
    merged: dict[str, Metric] = {}
    warnings: list[str] = []
    fresh = 0

    for code in (*AUTO_CODES, *SEARCH_CODES):
        spec = METRICS[code]
        candidate = fetched.get(code)
        if candidate is not None:
            merged[code] = candidate.model_copy(update={"stale": False})
            fresh += 1
            continue
        fresh_search = searched.get(code)
        if fresh_search is not None:
            merged[code] = fresh_search.model_copy(update={"stale": False})
            fresh += 1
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
    return merged, layers, warnings, source_status, fresh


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
            sources = await fetch_official(self.settings, previous)

            async with httpx.AsyncClient(
                timeout=httpx.Timeout(self.settings.http_timeout_seconds, connect=5.0),
                headers={"User-Agent": self.settings.source_user_agent},
                follow_redirects=True,
            ) as http:
                search_run = await self._run_search_stage(http, previous, today, dry_run)
                metrics, layers, warnings, source_status, fresh_count = merge_sources(
                    sources, previous, today, search_run.metrics
                )
                source_status = source_status + self._search_status(search_run)

                if not metrics:
                    if run_id is not None:
                        self.db.finish_run(run_id, "failed", error_summary="all sources failed")
                    return PipelineResult(
                        doc=None, error="all sources failed", run_id=run_id, search=search_run
                    )

                layers, ai_info = await self._run_layers_stage(
                    http, today, metrics, warnings, previous, search_run, dry_run
                )

            # 旧逻辑只看「指标在不在」，但 merge 会把上一份快照的旧值填进来，
            # 于是所有源全挂的当天也会写成 ok。改为按「本次是否取到新数据」判定：
            #   failed  — 一条新数据都没取到（全部沿用旧值）
            #   partial — 有条目缺失/陈旧，或有源失败
            #   ok      — 无告警且所有源正常
            any_source_failed = any(not item.ok for item in source_status)
            if fresh_count == 0:
                status = "failed"
            elif warnings or any_source_failed:
                status = "partial"
            else:
                status = "ok"
            doc = SnapshotDoc(
                snapshot_id=self.db.next_snapshot_id(today),
                as_of=today,
                generated_at=now,
                status=status,
                ai=ai_info,
                metrics=metrics,
                layers=layers,
                warnings=warnings,
                sources=source_status,
            )
            doc.validate_contract()
            stored = False
            if not dry_run:
                self.db.insert_snapshot(doc)
                self._store_evidence(doc.snapshot_id, search_run)
                stored = True
                if run_id is not None:
                    self.db.finish_run(
                        run_id,
                        status,
                        snapshot_id=doc.snapshot_id,
                        stats={
                            "metrics": len(metrics),
                            "warnings": len(warnings),
                            "searches": search_run.calls,
                            "credits": search_run.credits,
                        },
                    )
            return PipelineResult(
                doc=doc, stored=stored, run_id=run_id, search=search_run
            )
        except Exception as exc:  # noqa: BLE001 - run row must capture any failure
            if run_id is not None:
                self.db.finish_run(run_id, "failed", error_summary=type(exc).__name__)
            return PipelineResult(doc=None, error=type(exc).__name__, run_id=run_id)

    async def _run_search_stage(
        self,
        http: httpx.AsyncClient,
        previous: SnapshotDoc | None,
        today: date,
        dry_run: bool,
    ) -> SearchRun:
        if not self.settings.has_search:
            return SearchRun()
        # DDG 免费，六个字段可以全跑；Tavily 按 credit 计费，维持 5 条预算。
        per_run = (
            MAX_SEARCHES_PER_RUN
            if self.settings.search_backend.strip().lower() == "ddg"
            else DEFAULT_SEARCHES_PER_RUN
        )
        tasks = plan_searches(previous, self.db, today, limit=per_run)
        if not tasks:
            return SearchRun()
        client = self._search_client()
        deepseek = DeepSeekClient(self.settings)
        run = await run_searches(
            tasks,
            today=today,
            settings=self.settings,
            http=http,
            search_client=client,
            deepseek=deepseek,
        )
        if not dry_run:
            for task_result in run.task_results:
                self.db.mark_searched(task_result.code)
            self.db.cache_prune()
        return run

    def _search_client(self):
        """按配置选搜索后端；两者接口一致，切换只改 .env。"""
        backend = self.settings.search_backend.strip().lower()
        if backend == "tavily":
            
            return TavilyClient(
                self.settings,
                self.db,
                TavilyBudget(self.settings, self.db),
            )
        from app.sources.ddg import DuckDuckGoClient

        return DuckDuckGoClient(self.settings, self.db)

    async def _run_layers_stage(
        self,
        http: httpx.AsyncClient,
        today: date,
        metrics: dict[str, Metric],
        warnings: list[str],
        previous: SnapshotDoc | None,
        search_run: SearchRun,
        dry_run: bool,
    ) -> tuple[dict, AiInfo | None]:
        previous_layers = previous.layers if previous else {}
        if not self.settings.deepseek_api_key:
            return previous_layers, previous.ai if previous else None

        stale_codes = [w.split(":", 1)[1] for w in warnings if w.startswith("stale:")]
        missing_codes = [w.split(":", 1)[1] for w in warnings if w.startswith("missing:")]
        deepseek = DeepSeekClient(self.settings)
        reply = await deepseek.complete_json(
            http,
            LAYERS_SYSTEM,
            build_layers_prompt(today.isoformat(), metrics, stale_codes, missing_codes),
            max_tokens=1400,
        )
        if not dry_run:
            self.db.record_deepseek_usage(today, reply.prompt_tokens, reply.completion_tokens)
        if not reply.ok:
            return previous_layers, previous.ai if previous else None
        parsed = parse_layers(parse_json(reply.text))
        if parsed is None:
            return previous_layers, previous.ai if previous else None
        info = AiInfo(model=reply.model, updated_at=datetime.now(timezone.utc), prompt_version=PROMPT_VERSION)
        return _to_serializable_layers(parsed), info

    def _search_status(self, run: SearchRun) -> list[SourceStatus]:
        if run.calls == 0 and not run.errors and not run.task_results:
            return []
        filled = sum(1 for r in run.task_results if r.status == "filled")
        return [
            SourceStatus(
                id="tavily",
                ok=run.ok,
                metrics=filled,
                error="; ".join(run.errors) or None,
            )
        ]

    def _store_evidence(self, snapshot_id: str, run: SearchRun) -> None:
        for task_result in run.task_results:
            if task_result.status != "filled":
                continue
            metric = run.metrics.get(task_result.code)
            if metric is None or metric.provenance is None:
                continue
            self.db.insert_evidence(
                snapshot_id=snapshot_id,
                code=task_result.code,
                kind="search",
                url=metric.provenance.url,
                title=metric.provenance.title,
                retrieved_at=metric.provenance.retrieved_at.isoformat(timespec="seconds"),
                quote=metric.provenance.quote,
                confidence=metric.confidence,
            )


def _to_serializable_layers(notes: dict[str, LayerNote]) -> dict:
    from app.domain.models import LayerNote as ModelLayerNote

    return {
        key: ModelLayerNote(summary=note.summary, warnings=note.warnings)
        for key, note in notes.items()
    }
