from __future__ import annotations

from dataclasses import dataclass, field
from datetime import date

import httpx

from app.ai.deepseek import DeepSeekClient, parse_json
from app.ai.extract import (
    EXTRACT_SYSTEM,
    Evidence,
    Extraction,
    build_extract_prompt,
    parse_extraction,
    verify_quote,
)
from app.domain.metric_codes import METRICS
from app.domain.models import Metric, Provenance
from app.pipeline.plan import SearchTask, cache_expiry_days
from app.sources.base import now_utc
from app.sources.tavily import DEPTH_BASIC

MAX_EVIDENCE = 6


@dataclass
class SearchRun:
    """一次 run 的搜索阶段结果。"""

    metrics: dict[str, Metric] = field(default_factory=dict)
    task_results: list["TaskResult"] = field(default_factory=list)
    credits: int = 0
    calls: int = 0
    errors: list[str] = field(default_factory=list)

    @property
    def ok(self) -> bool:
        return not self.errors


@dataclass
class TaskResult:
    code: str
    status: str  # filled | not_found | rejected | quota | search_failed | ai_failed
    reason: str = ""
    evidence: list[Evidence] = field(default_factory=list)


async def run_searches(
    tasks: list[SearchTask],
    *,
    today: date,
    settings,
    http: httpx.AsyncClient,
    search_client,
    deepseek: DeepSeekClient,
) -> SearchRun:
    """按计划逐项搜索 + 抽取。

    每一项都是独立的：搜索失败或抽取被拒，只影响该 code，其他字段照常继续。
    [search_client] 需提供 `search(client, today, query, code, ...) -> SearchOutcome`，
    可以是 DuckDuckGo（免卡）或 Tavily（需 key）。
    """
    result = SearchRun()
    if not settings.has_search:
        result.errors.append("search_unavailable")
        return result
    for task in tasks:
        outcome = await search_client.search(
            http,
            today,
            task.query,
            task.code,
            depth=DEPTH_BASIC,
            max_results=5,
            cache_days=cache_expiry_days(task.spec),
            anchors=task.spec.anchor_terms,
        )
        result.calls += 1 if not outcome.cached else 0
        result.credits += outcome.credits
        if outcome.error == "quota":
            result.errors.append(f"quota:{task.code}")
            break  # 额度用尽，后面的字段今天不再尝试
        if outcome.error == "throttled":
            # DDG 限流：不当作字段级失败，但今天不再继续打，避免越打越封。
            result.errors.append(f"throttled:{task.code}")
            break
        if outcome.error is not None:
            result.errors.append(f"search:{task.code}:{outcome.error}")
            result.task_results.append(TaskResult(task.code, "search_failed", outcome.error))
            continue
        if not outcome.hits:
            result.task_results.append(TaskResult(task.code, "not_found", "no_hits"))
            continue

        evidence = _to_evidence(outcome.hits)
        if not settings.deepseek_api_key:
            result.errors.append("deepseek_key_missing")
            break
        reply = await deepseek.complete_json(
            http,
            EXTRACT_SYSTEM,
            build_extract_prompt(task.code, today, evidence),
            max_tokens=700,
        )
        if not reply.ok:
            result.errors.append(f"extract:{task.code}:{reply.error}")
            result.task_results.append(TaskResult(task.code, "ai_failed", reply.error or "ai"))
            continue

        extraction = parse_extraction(parse_json(reply.text), task.code, today, evidence)
        task_result = TaskResult(task.code, "rejected", extraction.rejection or "", evidence)
        if not extraction.found:
            task_result.status = "not_found"
            task_result.reason = extraction.rejection or extraction.reason or "not_found"
            result.task_results.append(task_result)
            continue
        if not verify_quote(extraction.quote or "", evidence, extraction.source_url):
            # 防幻觉：模型给出的 quote 在它声称的出处里找不到，整条丢弃。
            task_result.reason = "quote_not_in_evidence"
            result.task_results.append(task_result)
            continue

        spec = METRICS[task.code]
        metric = Metric(
            value=float(extraction.value),
            unit=spec.unit,
            as_of=extraction.as_of,
            source=_source_label(extraction.source_url),
            method="search",
            confidence=extraction.confidence,
            stale=False,
            note=_note(extraction, spec.unit),
            provenance=Provenance(
                kind="search",
                url=extraction.source_url,
                title=_title_for(extraction.source_url, evidence),
                quote=extraction.quote,
                retrieved_at=now_utc(),
            ),
        )
        result.metrics[task.code] = metric
        task_result.status = "filled"
        result.task_results.append(task_result)
    return result


def _to_evidence(hits) -> list[Evidence]:
    return [
        Evidence(index=i + 1, title=h.title, url=h.url, content=h.content)
        for i, h in enumerate(hits[:MAX_EVIDENCE])
    ]


def _note(extraction: Extraction, unit: str) -> str | None:
    parts: list[str] = []
    if extraction.reason:
        parts.append(extraction.reason[:160])
    return " · ".join(parts) or None


def _source_label(url: str | None) -> str:
    if not url:
        return "search"
    host = url.split("//", 1)[-1].split("/", 1)[0]
    return f"search: {host}"


def _title_for(url: str | None, evidence: list[Evidence]) -> str | None:
    for item in evidence:
        if item.url == url:
            return item.title or None
    return None
