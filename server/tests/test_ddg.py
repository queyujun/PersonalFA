from __future__ import annotations

import pytest

from app.sources.ddg import (
    DuckDuckGoClient,
    _html_to_text,
    _hits_from_cache,
    _hits_to_cache,
    parse_result_page,
)
from app.store.db import Database

# 真实 DDG lite 返回结构的精简版（标题行 + 摘要行交替）。
SAMPLE_PAGE = """
<table>
<tr><td>1.</td><td>
  <a rel="nofollow" href="https://www.fool.com/a" class='result-link'>GE Vernova&#x27;s $176 Billion Backlog</a>
</td></tr>
<tr><td class='result-snippet'>
  <b>GE</b> <b>Vernova&#x27;s</b> backlog reached $176 <b>billion</b> this quarter ...
</td></tr>
<tr><td>2.</td><td>
  <a rel="nofollow" href="https://www.reuters.com/b" class='result-link'>GE Vernova sees backlog topping $250 billion</a>
</td></tr>
<tr><td class='result-snippet'>Backlog to top $250 billion in 2027.</td></tr>
</table>
"""


def test_parse_pairs_titles_with_snippets() -> None:
    hits = parse_result_page(SAMPLE_PAGE)
    assert len(hits) == 2
    assert hits[0].url == "https://www.fool.com/a"
    assert "176 Billion Backlog" in hits[0].title
    assert "$176 billion" in hits[0].content
    assert "250 billion" in hits[1].content


def test_parse_unescapes_html_entities() -> None:
    hits = parse_result_page(SAMPLE_PAGE)
    # &#x27; 必须还原成 '，否则 quote 比对会因为实体转义而对不上。
    assert "Vernova's" in hits[0].title


def test_parse_handles_missing_snippet() -> None:
    page = """<a href="https://x.example/a" class='result-link'>Only title</a>"""
    hits = parse_result_page(page)
    assert len(hits) == 1
    assert hits[0].content == ""


def test_parse_ignores_non_https_results() -> None:
    page = """<a href="http://insecure.example/a" class='result-link'>bad</a>"""
    assert parse_result_page(page) == []


def test_parse_empty_page() -> None:
    assert parse_result_page("") == []
    assert parse_result_page("<html><body>No results.</body></html>") == []


def test_html_to_text_strips_scripts_and_tags() -> None:
    html = """
    <html><head><style>.x{color:red}</style><script>var a=1;</script></head>
    <body><h1>Title</h1><p>CoreWeave 2031 notes yielded 15.8%.</p></body></html>
    """
    text = _html_to_text(html)
    assert "CoreWeave 2031 notes yielded 15.8%." in text
    assert "var a=1" not in text
    assert "color:red" not in text


def test_cache_roundtrip_preserves_hits() -> None:
    from app.sources.tavily import SearchHit

    hits = [SearchHit("t", "https://x.example/a", "body")]
    restored = _hits_from_cache(_hits_to_cache(hits))
    assert restored is not None
    assert restored[0].url == "https://x.example/a"
    assert restored[0].content == "body"


def test_cache_rejects_corrupt_payload() -> None:
    assert _hits_from_cache("not json") is None
    assert _hits_from_cache('{"a":1}') is None


@pytest.fixture()
def db(tmp_path) -> Database:
    database = Database(tmp_path / "capex.db")
    database.init()
    return database


@pytest.mark.asyncio
async def test_throttled_response_is_reported(db: Database, monkeypatch) -> None:
    """DDG 用 202 表示被限流，必须显式上报而不是当成空结果。"""
    from datetime import date

    import httpx

    from app.sources.ddg import DDG_LITE_URL

    class FakeSettings:
        has_search = True

    client = DuckDuckGoClient(FakeSettings(), db)  # type: ignore[arg-type]

    attempts = {"n": 0}

    def handler(request: httpx.Request) -> httpx.Response:
        assert str(request.url) == DDG_LITE_URL
        attempts["n"] += 1
        return httpx.Response(202)

    transport = httpx.MockTransport(handler)
    monkeypatch.setattr("app.sources.ddg.RETRY_BACKOFF_SECONDS", 0.0)
    async with httpx.AsyncClient(transport=transport) as http:
        outcome = await client.search(http, date(2026, 12, 8), "q", "coreweave_ytm")

    assert outcome.error == "throttled"
    assert outcome.hits == []
    assert attempts["n"] == 2  # 退避重试一次后才放弃


# ---- 整页取段（关键词窗口） ----


def test_select_windows_keeps_only_anchor_context() -> None:
    from app.sources.ddg import select_windows

    page = (
        "Skip to main content Menu Markets Operations Library " * 40
        + " The 2026/2027 Base Residual Auction cleared at $329.17 per MW-day for UCAP. "
        + "Footer About Careers Contact Privacy " * 40
    )
    picked = select_windows(page, ("clearing price", "MW-day", "auction"))
    assert "$329.17 per MW-day for UCAP" in picked
    # 导航垃圾应被挤掉，输出远小于原页。
    assert len(picked) < len(page) // 2


def test_select_windows_falls_back_to_head_when_no_anchor_hit() -> None:
    from app.sources.ddg import MAX_PAGE_CHARS, select_windows

    page = "alpha beta gamma " * 1000
    picked = select_windows(page, ("nonexistent-term",))
    assert len(picked) <= MAX_PAGE_CHARS
    assert picked.startswith("alpha beta gamma")


def test_select_windows_without_anchors_returns_head() -> None:
    from app.sources.ddg import MAX_PAGE_CHARS, select_windows

    page = "x" * (MAX_PAGE_CHARS * 3)
    assert len(select_windows(page, ())) == MAX_PAGE_CHARS


def test_select_windows_merges_overlapping_hits() -> None:
    from app.sources.ddg import select_windows

    page = "backlog " * 200
    picked = select_windows(page, ("backlog",), max_chars=800, radius=160)
    # 重叠区间合并后不应产生重复拼接的碎片。
    assert picked.count("backlog") > 0
    assert len(picked) <= 800


# ---- PDF 正文提取 ----


def test_pdf_to_text_rejects_non_pdf_bytes() -> None:
    from app.sources.ddg import _pdf_to_text

    assert _pdf_to_text(b"") is None
    assert _pdf_to_text(b"not a pdf at all") is None
    assert _pdf_to_text(b"<html>hello</html>") is None


def test_pdf_to_text_extracts_real_pdf() -> None:
    """用一个最小合法 PDF 验证提取链路（内容为纯文本，无压缩）。"""
    from app.sources.ddg import _pdf_to_text

    body = b"BT /F1 12 Tf 72 720 Td (BRA cleared at $329.17 per MW-day UCAP) Tj ET"
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
        b"/Resources << /Font << /F1 5 0 R >> >> >>",
        b"<< /Length " + str(len(body)).encode() + b" >>\nstream\n" + body + b"\nendstream",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    ]
    out = bytearray(b"%PDF-1.4\n")
    offsets = []
    for i, obj in enumerate(objects, start=1):
        offsets.append(len(out))
        out += f"{i} 0 obj\n".encode() + obj + b"\nendobj\n"
    xref_at = len(out)
    out += f"xref\n0 {len(objects) + 1}\n".encode()
    out += b"0000000000 65535 f \n"
    for off in offsets:
        out += f"{off:010d} 00000 n \n".encode()
    out += f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\nstartxref\n{xref_at}\n%%EOF\n".encode()

    text = _pdf_to_text(bytes(out))
    assert text is not None
    assert "329.17" in text
