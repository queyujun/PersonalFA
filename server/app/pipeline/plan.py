from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime, timezone

from app.domain.metric_codes import METRICS, MetricSpec
from app.domain.models import Metric, SnapshotDoc
from app.store.db import Database

# 单次 run 的搜索条数上限。
# DDG 免费，只受速率限制，可以把六个字段全部跑一遍；Tavily 按 credit 计费，
# 沿用计划里「每次 run 最多 5 条」的预算。上限取两者较大值，由调用方按后端选择。
MAX_SEARCHES_PER_RUN = 8
DEFAULT_SEARCHES_PER_RUN = 5


@dataclass(frozen=True)
class SearchTask:
    code: str
    spec: MetricSpec
    reason: str  # "missing" | "stale" | "unknown-age"

    @property
    def query(self) -> str:
        return self.spec.query

    @property
    def interval_days(self) -> int:
        return self.spec.search_interval_days


def plan_searches(
    previous: SnapshotDoc | None,
    db: Database,
    today: date,
    limit: int = DEFAULT_SEARCHES_PER_RUN,
) -> list[SearchTask]:
    """挑出今天值得搜的字段。

    顺序依据计划里的优先级（融资层最敏感），再按「最久没搜」排序：
    1. 缺失（previous 里没有）优先；
    2. 过期（超过 freshness_days）其次；
    3. 跳过距上次搜索不足 `search_interval_days` 的字段（PJM 30 天、订单增速 45 天）；
    4. 最多 [limit] 条，且**永远不超过** [MAX_SEARCHES_PER_RUN]——
       额度上限是硬约束，不接受调用方放宽。
    """
    effective_limit = max(0, min(limit, MAX_SEARCHES_PER_RUN))
    candidates: list[tuple[int, SearchTask]] = []
    for code, spec in METRICS.items():
        if not spec.searchable:
            continue
        prior = previous.metrics.get(code) if previous else None
        reason = _reason(prior, spec, today)
        if reason is None:
            continue
        if not _past_interval(db, code, spec, today):
            continue
        candidates.append((_priority(code), SearchTask(code=code, spec=spec, reason=reason)))

    candidates.sort(key=lambda item: (item[0], item[1].code))
    return [task for _, task in candidates[:effective_limit]]


def _reason(prior: Metric | None, spec: MetricSpec, today: date) -> str | None:
    if prior is None:
        return "missing"
    if (today - prior.as_of).days > spec.freshness_days:
        return "stale"
    return None


def _past_interval(db: Database, code: str, spec: MetricSpec, today: date) -> bool:
    last = db.last_search_at(code)
    if last is None:
        return True
    try:
        last_day = datetime.fromisoformat(last).date()
    except ValueError:
        return True
    if spec.search_interval_days <= 0:
        return True
    return (today - last_day).days >= spec.search_interval_days


def _priority(code: str) -> int:
    """数值越小越先搜；对应计划的优先级表。"""
    return {
        "coreweave_ytm": 1,
        "cloud_operating_margin": 2,
        "pjm_capacity_price": 3,
        "gev_backlog": 4,
        "eia_monthly_additions": 5,
        "ex_frontier_order_growth": 6,
    }.get(code, 99)


def cache_expiry_days(spec: MetricSpec) -> int:
    """缓存时长：更新慢的指标缓存更久，避免重复烧额度。"""
    if spec.search_interval_days >= 30:
        return 30
    if spec.search_interval_days >= 14:
        return 14
    return 3


def utc_today() -> date:
    return datetime.now(timezone.utc).date()
