from __future__ import annotations

import html
import io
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

# 摘要里通常已经包含目标数字；抓原文页补正文，用于摘要没数字的指标（PJM 报告、AWS 分部表）。
MAX_FETCH_PAGES = 3
MAX_PAGE_CHARS = 2600
MAX_RETRIES = 2
RETRY_BACKOFF_SECONDS = 6.0
# PJM 的 BRA 报告是 PDF（约 1.2 MB）；只读前若干页，出清价通常在前几页。
MAX_PDF_BYTES = 8 * 1024 * 1024
MAX_PDF_PAGES = 20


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
        anchors: tuple[str, ...] = (),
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
        hits = await self._enrich(client, hits, anchors)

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

    async def _enrich(
        self,
        client: httpx.AsyncClient,
        hits: list[SearchHit],
        anchors: tuple[str, ...] = (),
    ) -> list[SearchHit]:
        """抓原文补正文。

        给了 [anchors] 时**总是**抓前 [MAX_FETCH_PAGES] 条：摘要里出现数字并不代表
        它就是目标值（`-0.78 (-0.30%)` 这种股价数字随处可见），而目标表格往往在
        页面正文里。整页会经 [select_windows] 裁到关键词附近，抓多了也不会撑爆 prompt。
        没给锚点（或摘要已经很完整）时按需抓，避免无谓请求。
        """
        if not hits:
            return hits
        enriched: list[SearchHit] = []
        fetched = 0
        for hit in hits:
            if anchors:
                needs_fetch = fetched < MAX_FETCH_PAGES
            else:
                needs_fetch = fetched < 1 and (
                    len(hit.content) < 300 or not any(ch.isdigit() for ch in hit.content)
                )
            if not needs_fetch:
                enriched.append(hit)
                continue
            body = await self._fetch_page(client, hit.url, anchors)
            fetched += 1
            if body and len(body) > len(hit.content):
                enriched.append(SearchHit(hit.title, hit.url, body, hit.score))
            else:
                enriched.append(hit)
        return enriched

    async def _fetch_page(
        self,
        client: httpx.AsyncClient,
        url: str,
        anchors: tuple[str, ...] = (),
    ) -> str | None:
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
            # PJM 的 BRA 出清价只在 PDF 里；其余二进制（XLSX 等）仍然跳过。
            content_type = response.headers.get("content-type", "").split(";")[0].strip().lower()
            if content_type == "application/pdf":
                text = _pdf_to_text(response.content)
            elif content_type in ("text/html", "application/xhtml+xml", "text/plain"):
                text = _html_to_text(response.text)
            else:
                return None
        except httpx.HTTPError:
            return None
        if not text or _BLOCKED_PAGE.search(text[:600]):
            return None
        return select_windows(text, anchors)


def select_windows(
    text: str,
    anchors: tuple[str, ...],
    max_chars: int = MAX_PAGE_CHARS,
    radius: int = 320,
) -> str:
    """从整页正文里挑出「命中关键词附近的段落」。

    整页转纯文本后往往以导航/菜单开头（`Skip to main content … Markets & Operations …`），
    目标数字在几千字之后；不裁剪的话提取模型根本看不到。这里按关键词命中位置
    取上下文窗口，再合并重叠区间，最后按出现顺序拼接——既保留原句完整性，
    又把无关的导航垃圾挤出去。
    """
    if not text:
        return ""
    if not anchors:
        return text[:max_chars]

    lowered = text.lower()
    spans: list[tuple[int, int]] = []
    for anchor in anchors:
        needle = anchor.lower()
        start = 0
        while True:
            hit = lowered.find(needle, start)
            if hit < 0:
                break
            spans.append((max(0, hit - radius), min(len(text), hit + radius)))
            start = hit + len(needle)
            if len(spans) >= 80:
                break
    if not spans:
        return text[:max_chars]

    spans.sort()
    merged: list[list[int]] = []
    for begin, end in spans:
        if merged and begin <= merged[-1][1]:
            merged[-1][1] = max(merged[-1][1], end)
        else:
            merged.append([begin, end])

    pieces: list[str] = []
    total = 0
    for begin, end in merged:
        piece = text[begin:end]
        if total + len(piece) > max_chars:
            piece = piece[: max_chars - total]
        if piece:
            pieces.append(piece)
            total += len(piece)
        if total >= max_chars:
            break
    return " ".join(pieces) if pieces else text[:max_chars]


def _pdf_to_text(content: bytes) -> str | None:
    """PDF → 纯文本。失败一律返回 None（PDF 解析库会抛各种异常，不值得逐个区分）。"""
    if not content or len(content) > MAX_PDF_BYTES:
        return None
    try:
        from pypdf import PdfReader

        reader = PdfReader(io.BytesIO(content))
        chunks = [page.extract_text() or "" for page in reader.pages[:MAX_PDF_PAGES]]
        text = " ".join(" ".join(chunks).split())
    except Exception:  # noqa: BLE001 - 第三方解析器的异常类型不稳定
        return None
    return text or None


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
