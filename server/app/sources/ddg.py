from __future__ import annotations

import html
import re
from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone

import httpx

from app.config import Settings
from app.store.db import Database
from app.sources.tavily import SearchHit, SearchOutcome, query_hash

DDG_LITE_URL = "https://lite.duckduckgo.com/lite/"

# DDG 有速率限制，且对「声称是完整 Chrome、行为却不像浏览器」的请求更敏感：
# 实测完整 Chrome UA 返回 202（被拦），简短标识 UA 返回 200。别改成完整浏览器 UA。
BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64)"

# 摘要里通常已经包含目标数字；抓原文页只在前几条摘要都不含关键词时才做。
MAX_FETCH_PAGES = 2
MAX_PAGE_CHARS = 6000
MAX_RETRIES = 2
RETRY_BACKOFF_SECONDS = 6.0


@dataclass(frozen=True)
class DdgSearch:
    hits: list[SearchHit]
    credits: int = 0
    cached: bool = False
    error: str | None = None

    @property
    def ok(self) -> bool:
        return self.error is None


_RESULT_LINK = re.compile(
    r"""<a[^>]*href="(?P<url>https?://[^"]+)"[^>]*class=['"]result-link['"][^>]*>(?P<title>.*?)</a>""",
    re.S,
)
_SNIPPET = re.compile(r"<td[^>]*class=['\"]result-snippet['\"][^>]*>(?P<body>.*?)</td>", re.S)
_TAG = re.compile(r"<[^>]+>")
_BLOCKED_PAGE = re.compile(
    r"(captcha|are you a robot|unusual traffic|access denied|enable javascript)",
    re.I,
)


def parse_result_page(page: str) -> list[SearchHit]:
    """解析 DDG lite 结果页。

    页面结构是「一行标题、一行摘要」交替出现，因此按出现顺序配对：
    第 i 个 result-link 对应第 i 个 result-snippet。缺摘要的条目退化为空正文。
    """
    links = [
        (m.group("url"), _clean(m.group("title")))
        for m in _RESULT_LINK.finditer(page)
    ]
    snippets = [_clean(m.group("body")) for m in _SNIPPET.finditer(page)]
    hits: list[SearchHit] = []
    for index, (url, title) in enumerate(links):
        if not url.startswith("https://"):
            continue
        snippet = snippets[index] if index < len(snippets) else ""
        hits.append(SearchHit(title=title, url=url, content=snippet))
    return hits


def _clean(fragment: str) -> str:
    text = _TAG.sub(" ", fragment)
    text = html.unescape(text)
    return " ".join(text.split())


class DuckDuckGoClient:
    """DuckDuckGo lite 搜索（免注册、免 API key、无需银行卡）。

    与 [app.sources.tavily.TavilyClient] 同样的接口语义，便于在配置里切换：
    - 缓存命中不重发请求；
    - 只保留 https 结果；
    - 不做额度记账（没有额度概念），但保留 `credits=0`。
    """

    def __init__(self, settings: Settings, db: Database):
        self.settings = settings
        self.db = db
        self._last_request_at: float = 0.0

    async def search(
        self,
        client: httpx.AsyncClient,
        today: date,
        query: str,
        code: str,
        *,
        depth: str = "basic",
        max_results: int = 5,
        cache_days: int = 3,
    ) -> SearchOutcome:
        qhash = query_hash(query, "ddg")
        cached = self.db.cache_get(qhash)
        if cached is not None:
            hits = _hits_from_cache(cached)
            if hits is not None:
                return SearchOutcome(hits=hits, credits=0, cached=True)

        page: str | None = None
        for attempt in range(MAX_RETRIES):
            await self._throttle()
            try:
                response = await client.post(
                    DDG_LITE_URL,
                    data={"q": query, "kl": "us-en"},
                    headers={
                        "User-Agent": BROWSER_UA,
                        "Accept": "text/html,application/xhtml+xml",
                        "Accept-Language": "en-US,en;q=0.9",
                        "Referer": "https://lite.duckduckgo.com/",
                    },
                )
            except httpx.HTTPError as exc:
                return SearchOutcome(hits=[], credits=0, error=type(exc).__name__)

            if response.status_code == 202:
                # 限流：退避后重试一次。仍失败才上报 throttled，让管道停手。
                if attempt + 1 < MAX_RETRIES:
                    import asyncio

                    await asyncio.sleep(RETRY_BACKOFF_SECONDS)
                    continue
                return SearchOutcome(hits=[], credits=0, error="throttled")
            if not response.is_success:
                return SearchOutcome(hits=[], credits=0, error=f"http_{response.status_code}")
            page = response.text
            break

        if page is None:
            return SearchOutcome(hits=[], credits=0, error="throttled")

        hits = parse_result_page(page)[:max_results]
        if not hits:
            return SearchOutcome(hits=[], credits=0, error=None)  # 空结果不是错误
        hits = await self._enrich(client, hits)

        expires = (datetime.now(timezone.utc) + timedelta(days=cache_days)).isoformat(timespec="seconds")
        self.db.cache_put(
            qhash,
            code,
            query,
            _hits_to_cache(hits),
            expires,
        )
        return SearchOutcome(hits=hits, credits=0)

    async def _throttle(self) -> None:
        """两次请求之间至少间隔 1.2 秒，避免被 DDG 判成爬虫。"""
        import asyncio
        import time

        elapsed = time.monotonic() - self._last_request_at
        if elapsed < 1.2:
            await asyncio.sleep(1.2 - elapsed)
        self._last_request_at = time.monotonic()

    async def _enrich(self, client: httpx.AsyncClient, hits: list[SearchHit]) -> list[SearchHit]:
        """摘要太短时抓原文页补正文；只抓前几条，失败不影响其余结果。"""
        if not hits:
            return hits
        enriched: list[SearchHit] = []
        fetched = 0
        for hit in hits:
            if len(hit.content) >= 400 or fetched >= MAX_FETCH_PAGES:
                enriched.append(hit)
                continue
            body = await self._fetch_page(client, hit.url)
            fetched += 1
            if body and len(body) > len(hit.content):
                enriched.append(SearchHit(hit.title, hit.url, body, hit.score))
            else:
                enriched.append(hit)
        return enriched

    async def _fetch_page(self, client: httpx.AsyncClient, url: str) -> str | None:
        if not url.startswith("https://"):
            return None
        await self._throttle()
        try:
            response = await client.get(
                url,
                headers={"User-Agent": BROWSER_UA, "Accept": "text/html"},
                follow_redirects=True,
            )
            if not response.is_success:
                return None
            if response.headers.get("content-type", "").split(";")[0] not in (
                "text/html",
                "application/xhtml+xml",
            ):
                return None
            text = _html_to_text(response.text)
        except httpx.HTTPError:
            return None
        if not text or _BLOCKED_PAGE.search(text[:600]):
            return None
        return text[:MAX_PAGE_CHARS]


def _html_to_text(page: str) -> str:
    """粗粒度正文提取：去掉 script/style，压掉标签与多余空白。

    不做「正文区域」识别——抽取只需要关键词附近的句子，全文反而更好用。
    """
    page = re.sub(r"(?is)<(script|style|noscript|svg)[^>]*>.*?</\1>", " ", page)
    page = re.sub(r"(?is)<!--.*?-->", " ", page)
    text = _TAG.sub(" ", page)
    text = html.unescape(text)
    return " ".join(text.split())


def _hits_to_cache(hits: list[SearchHit]) -> str:
    import json

    return json.dumps(
        [{"title": h.title, "url": h.url, "content": h.content, "score": h.score} for h in hits],
        ensure_ascii=False,
    )


def _hits_from_cache(raw: str) -> list[SearchHit] | None:
    import json

    try:
        data = json.loads(raw)
    except ValueError:
        return None
    if not isinstance(data, list):
        return None
    hits: list[SearchHit] = []
    for item in data:
        if not isinstance(item, dict):
            continue
        url = str(item.get("url") or "")
        if not url.startswith("https://"):
            continue
        hits.append(
            SearchHit(
                title=str(item.get("title") or ""),
                url=url,
                content=str(item.get("content") or ""),
                score=float(item.get("score") or 0.0),
            )
        )
    return hits
