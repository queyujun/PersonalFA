from __future__ import annotations

import hashlib
import json
from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone

import httpx

from app.config import Settings
from app.store.db import Database

TAVILY_URL = "https://api.tavily.com/search"

# basic = 1 credit, advanced = 2 credits (Tavily pricing as of 2026).
DEPTH_BASIC = "basic"
DEPTH_ADVANCED = "advanced"


@dataclass(frozen=True)
class SearchHit:
    """单条搜索结果。正文可能被 Tavily 截断，够抽取用即可。"""

    title: str
    url: str
    content: str
    score: float = 0.0

    def label(self) -> str:
        return self.title.strip() or self.url


@dataclass(frozen=True)
class SearchOutcome:
    hits: list[SearchHit]
    credits: int
    cached: bool = False
    error: str | None = None

    @property
    def ok(self) -> bool:
        return self.error is None


def query_hash(query: str, depth: str) -> str:
    return hashlib.sha256(f"{query.strip().lower()}|{depth}".encode()).hexdigest()


class TavilyBudget:
    """每日/每月额度的门闩；不通过就不发请求。"""

    def __init__(self, settings: Settings, db: Database):
        self.settings = settings
        self.db = db

    def reserve(self, today: date, cost: int) -> bool:
        if self.db.monthly_search_credits(today) + cost > self.settings.tavily_monthly_cap:
            return False
        return self.db.try_reserve_search(today, cost, self.settings.tavily_daily_cap)


class TavilyClient:
    """Tavily 搜索（只读公开网页；不登录、不绕付费墙）。

    约束：
    - 每个查询先查缓存，命中直接返回（`cached=True`，不耗额度）；
    - 额度由 [TavilyBudget] 原子占用，超限返回 `error="quota"`，绝不超发；
    - API Key 只进请求体（Tavily 的协议要求），不进日志、不进快照。
    """

    def __init__(self, settings: Settings, db: Database, budget: TavilyBudget):
        self.settings = settings
        self.db = db
        self.budget = budget

    async def search(
        self,
        client: httpx.AsyncClient,
        today: date,
        query: str,
        code: str,
        *,
        depth: str = DEPTH_BASIC,
        max_results: int = 5,
        cache_days: int = 3,
    ) -> SearchOutcome:
        qhash = query_hash(query, depth)
        cached = self.db.cache_get(qhash)
        if cached is not None:
            hits = _parse_hits(cached)
            if hits is not None:
                return SearchOutcome(hits=hits, credits=0, cached=True)

        cost = 2 if depth == DEPTH_ADVANCED else 1
        if not self.budget.reserve(today, cost):
            return SearchOutcome(hits=[], credits=0, error="quota")

        payload = {
            "query": query,
            "search_depth": depth,
            "max_results": max_results,
            "include_answer": False,
            "include_raw_content": False,
        }
        try:
            response = await client.post(
                TAVILY_URL,
                json={**payload, "api_key": self.settings.tavily_api_key},
                headers={"Content-Type": "application/json"},
            )
            response.raise_for_status()
            body = response.json()
        except httpx.HTTPError as exc:
            return SearchOutcome(hits=[], credits=cost, error=type(exc).__name__)
        except ValueError:
            return SearchOutcome(hits=[], credits=cost, error="bad_json")

        actual = _actual_credits(body, default=cost)
        if actual != cost:
            self.db.record_search_usage(today, actual - cost)

        hits = _parse_hits_from_body(body)
        if hits is None:
            return SearchOutcome(hits=[], credits=actual, error="bad_payload")

        expires = (datetime.now(timezone.utc) + timedelta(days=cache_days)).isoformat(timespec="seconds")
        self.db.cache_put(qhash, code, query, json.dumps(_hits_to_raw(hits), ensure_ascii=False), expires)
        return SearchOutcome(hits=hits, credits=actual)


def _actual_credits(body: dict, default: int) -> int:
    usage = body.get("usage")
    if isinstance(usage, dict):
        credits = usage.get("credits")
        if isinstance(credits, (int, float)) and credits > 0:
            return int(credits)
    return default


def _hits_to_raw(hits: list[SearchHit]) -> list[dict]:
    return [
        {"title": h.title, "url": h.url, "content": h.content, "score": h.score}
        for h in hits
    ]


def _parse_hits_from_body(body: dict) -> list[SearchHit] | None:
    results = body.get("results")
    if results is None:
        return []
    if not isinstance(results, list):
        return None
    hits: list[SearchHit] = []
    for item in results:
        if not isinstance(item, dict):
            continue
        url = str(item.get("url") or "").strip()
        if not url.startswith("https://"):
            continue
        content = str(item.get("content") or "").strip()
        hits.append(
            SearchHit(
                title=str(item.get("title") or "").strip(),
                url=url,
                content=content,
                score=float(item.get("score") or 0.0),
            )
        )
    return hits


def _parse_hits(raw_json: str) -> list[SearchHit] | None:
    try:
        data = json.loads(raw_json)
    except ValueError:
        return None
    if not isinstance(data, list):
        return None
    return _parse_hits_from_body({"results": data})
