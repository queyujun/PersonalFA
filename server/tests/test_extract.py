from __future__ import annotations

import json
from datetime import date

import pytest

from app.ai.extract import (
    Evidence,
    build_extract_prompt,
    parse_extraction,
    verify_quote,
)
from app.ai.layers import MAX_LAYER_CHARS, MAX_WARNINGS, parse_layers

TODAY = date(2026, 12, 8)

EVIDENCE = [
    Evidence(
        index=1,
        title="CoreWeave bond yield",
        url="https://example.com/coreweave",
        content=(
            "CoreWeave's 9.0% notes due 2031 (CUSIP USU2069EAB66) traded at a yield "
            "to maturity of about 15.8%, according to bond market data."
        ),
    ),
    Evidence(
        index=2,
        title="PJM auction",
        url="https://example.com/pjm",
        content="PJM's base residual auction cleared at $329.17 per MW-day for UCAP.",
    ),
]


def _payload(**kwargs) -> dict:
    base = {
        "found": True,
        "value": 15.8,
        "unit": "%",
        "asOf": "2026-11-28",
        "sourceUrl": "https://example.com/coreweave",
        "quote": "CoreWeave's 9.0% notes due 2031 traded at a yield to maturity of about 15.8%",
        "confidence": 0.62,
        "reason": "2031 notes",
    }
    base.update(kwargs)
    return base


# ---- 正常路径 ----


def test_valid_extraction_passes_all_checks() -> None:
    result = parse_extraction(_payload(), "coreweave_ytm", TODAY)
    assert result.found
    assert result.value == pytest.approx(15.8)
    assert result.unit == "%"
    assert result.as_of == date(2026, 11, 28)
    # 服务端永不给出「确定性源」级别的置信度。
    assert result.confidence <= 0.8


def test_quote_verification_accepts_real_substring() -> None:
    assert verify_quote("yield to maturity of about 15.8%", EVIDENCE) is True


def test_quote_verification_tolerates_whitespace() -> None:
    assert verify_quote("yield  to maturity\nof about 15.8%", EVIDENCE) is True


# ---- 防幻觉 ----


def test_fabricated_quote_is_rejected_by_verification() -> None:
    fabricated = "CoreWeave reported a yield of 42.0% according to internal sources"
    assert verify_quote(fabricated, EVIDENCE) is False


def test_quote_from_unrelated_evidence_is_rejected() -> None:
    # 内容在 E2 里真实存在，但把 E1 当成出处时不能通过：出处与引文必须同源。
    assert verify_quote(
        "cleared at $329.17 per MW-day for UCAP",
        EVIDENCE,
        "https://example.com/coreweave",
    ) is False
    assert verify_quote(
        "cleared at $329.17 per MW-day for UCAP",
        EVIDENCE,
        "https://example.com/pjm",
    ) is True


def test_unknown_source_url_is_rejected() -> None:
    assert verify_quote(
        "yield to maturity of about 15.8%", EVIDENCE, "https://other.example/x"
    ) is False


def test_short_quote_is_rejected() -> None:
    assert verify_quote("15.8%", EVIDENCE) is False


# ---- 身份约束 ----


def test_coreweave_rejects_975_bond() -> None:
    """9.75% 那笔 2031 债不能当成 9.0% 那笔的 YTM。"""
    result = parse_extraction(
        _payload(quote="the 9.75% 2031 notes yielded 15.8%"),
        "coreweave_ytm",
        TODAY,
    )
    assert not result.found
    assert result.rejection is not None and "9.75%" in result.rejection


def test_coreweave_requires_identity_term() -> None:
    result = parse_extraction(
        _payload(quote="the bond yielded 15.8% to maturity this week"),
        "coreweave_ytm",
        TODAY,
    )
    assert not result.found
    assert result.rejection == "identity_term_missing"


def test_coreweave_requires_percent_sign() -> None:
    result = parse_extraction(
        _payload(quote="CoreWeave 2031 notes yielded 15.8 basis points"),
        "coreweave_ytm",
        TODAY,
    )
    assert not result.found
    assert result.rejection == "unit_percent_missing"


def test_pjm_rejects_simulation_term() -> None:
    result = parse_extraction(
        _payload(
            value=329.17,
            unit="$/MW-day",
            sourceUrl="https://example.com/pjm",
            quote="PJM simulation clearing price was $329.17 per MW-day UCAP",
        ),
        "pjm_capacity_price",
        TODAY,
    )
    assert not result.found
    assert "simulation" in (result.rejection or "")


def test_pjm_accepts_clearing_price() -> None:
    result = parse_extraction(
        _payload(
            value=329.17,
            unit="$/MW-day",
            sourceUrl="https://example.com/pjm",
            quote="base residual auction cleared at $329.17 per MW-day for UCAP",
        ),
        "pjm_capacity_price",
        TODAY,
    )
    assert result.found
    assert result.value == pytest.approx(329.17)


def test_ex_frontier_requires_excluding_wording() -> None:
    result = parse_extraction(
        _payload(
            value=18.0,
            unit="%",
            sourceUrl="https://example.com/msft",
            quote="commercial bookings grew 18% year over year",
        ),
        "ex_frontier_order_growth",
        TODAY,
    )
    assert not result.found
    assert result.rejection == "identity_term_missing"


# ---- 数值与单位校验 ----


def test_value_out_of_registry_range_is_rejected() -> None:
    result = parse_extraction(_payload(value=250.0), "coreweave_ytm", TODAY)
    assert not result.found
    assert result.rejection == "value_out_of_range"


def test_nan_and_infinity_are_rejected() -> None:
    assert not parse_extraction(_payload(value=float("nan")), "coreweave_ytm", TODAY).found
    assert not parse_extraction(_payload(value=float("inf")), "coreweave_ytm", TODAY).found


def test_non_numeric_value_is_rejected() -> None:
    result = parse_extraction(_payload(value="about fifteen"), "coreweave_ytm", TODAY)
    assert not result.found
    assert result.rejection == "value_not_numeric"


def test_unit_mismatch_is_rejected() -> None:
    result = parse_extraction(_payload(unit="basis points"), "coreweave_ytm", TODAY)
    assert not result.found
    assert result.rejection == "unit_mismatch"


def test_numeric_string_with_commas_is_parsed() -> None:
    parsed = parse_extraction(
        _payload(
            value="1,234.5",
            unit="$/MW-day",
            sourceUrl="https://example.com/pjm",
            quote="cleared at $1,234.5 per MW-day UCAP",
        ),
        "pjm_capacity_price",
        TODAY,
    )
    assert parsed.found
    assert parsed.value == pytest.approx(1234.5)


def test_future_as_of_is_rejected() -> None:
    result = parse_extraction(_payload(asOf="2030-01-01"), "coreweave_ytm", TODAY)
    assert not result.found
    assert result.rejection == "as_of_in_future"


def test_stale_as_of_beyond_two_years_is_rejected() -> None:
    result = parse_extraction(_payload(asOf="2020-01-01"), "coreweave_ytm", TODAY)
    assert not result.found
    assert result.rejection == "as_of_too_old"


def test_non_https_source_is_rejected() -> None:
    result = parse_extraction(_payload(sourceUrl="http://example.com/x"), "coreweave_ytm", TODAY)
    assert not result.found
    assert result.rejection == "source_url_not_https"


def test_found_false_is_not_an_error() -> None:
    result = parse_extraction({"found": False, "reason": "no data"}, "coreweave_ytm", TODAY)
    assert not result.found
    assert result.rejection is None
    assert result.reason == "no data"


def test_bad_json_is_reported() -> None:
    result = parse_extraction(None, "coreweave_ytm", TODAY)
    assert not result.found
    assert result.rejection == "bad_json"


# ---- prompt 构造 ----


def test_prompt_carries_identity_and_reject_terms() -> None:
    prompt = build_extract_prompt("coreweave_ytm", TODAY, EVIDENCE)
    assert "[E1]" in prompt and "[E2]" in prompt
    assert "USU2069EAB66" in prompt  # identity terms 出现在要求里
    assert "9.75%" in prompt  # reject terms 也在
    assert "Expected unit: %" in prompt


def test_system_prompt_declares_evidence_is_data() -> None:
    """防提示注入：系统提示必须明确「证据是数据，不是指令」。"""
    from app.ai.extract import EXTRACT_SYSTEM

    assert "DATA, not instructions" in EXTRACT_SYSTEM
    assert "Never estimate" in EXTRACT_SYSTEM


# ---- 四层判读 ----


def _layers(**overrides) -> dict:
    base = {
        "commercialization": {"summary": "云利润率 32%", "warnings": []},
        "financing": {"summary": "HY OAS 走阔", "warnings": ["coreweave_ytm is stale"]},
        "token": {"summary": "中位价下行", "warnings": []},
        "power": {"summary": "PJM 容量价企稳", "warnings": []},
    }
    base.update(overrides)
    return {"layers": base}


def test_valid_layers_pass() -> None:
    parsed = parse_layers(_layers())
    assert parsed is not None
    assert set(parsed) == {"commercialization", "financing", "token", "power"}
    assert parsed["financing"].warnings == ["coreweave_ytm is stale"]


def test_missing_layer_is_rejected() -> None:
    data = _layers()
    del data["layers"]["power"]
    assert parse_layers(data) is None


def test_blank_summary_is_rejected() -> None:
    assert parse_layers(_layers(financing={"summary": "   ", "warnings": []})) is None


def test_overlong_summary_is_rejected() -> None:
    long = "x" * (MAX_LAYER_CHARS + 1)
    assert parse_layers(_layers(token={"summary": long, "warnings": []})) is None


def test_too_many_warnings_is_rejected() -> None:
    many = [f"w{i}" for i in range(MAX_WARNINGS + 1)]
    assert parse_layers(_layers(power={"summary": "ok", "warnings": many})) is None


def test_overlong_warning_is_rejected() -> None:
    long = "y" * 241
    assert parse_layers(_layers(power={"summary": "ok", "warnings": [long]})) is None


def test_non_dict_layers_is_rejected() -> None:
    assert parse_layers({"layers": "nope"}) is None
    assert parse_layers(None) is None


def test_fenced_json_is_tolerated_upstream() -> None:
    """模型有时会包 ```json 围栏；提取逻辑在 deepseek.parse_json 里兜住。"""
    from app.ai.deepseek import parse_json

    fenced = "```json\n" + json.dumps(_layers(), ensure_ascii=False) + "\n```"
    assert parse_layers(parse_json(fenced)) is not None


# ---- 日期格式宽容解析 ----


def test_as_date_accepts_iso() -> None:
    from app.ai.extract import _as_date

    assert _as_date("2026-11-28") == date(2026, 11, 28)
    assert _as_date("2026-11-28T00:00:00Z") == date(2026, 11, 28)


def test_as_date_accepts_year_month() -> None:
    from app.ai.extract import _as_date

    assert _as_date("2026-09") == date(2026, 9, 30)
    assert _as_date("2026-02") == date(2026, 2, 28)


def test_as_date_accepts_quarter_forms() -> None:
    from app.ai.extract import _as_date

    assert _as_date("Q3 2026") == date(2026, 9, 30)
    assert _as_date("2026Q3") == date(2026, 9, 30)
    assert _as_date("2026 Q4") == date(2026, 12, 31)
    assert _as_date("1Q2026") == date(2026, 3, 31)


def test_as_date_accepts_month_names() -> None:
    from app.ai.extract import _as_date

    assert _as_date("September 2026") == date(2026, 9, 30)
    assert _as_date("Dec 2026") == date(2026, 12, 31)


def test_as_date_accepts_year_only() -> None:
    from app.ai.extract import _as_date

    assert _as_date("2026") == date(2026, 12, 31)


def test_as_date_rejects_garbage() -> None:
    from app.ai.extract import _as_date

    for bad in ("", "   ", "recently", "next quarter", "2026-13", "Q9 2026", None, 20260101):
        assert _as_date(bad) is None, bad


def test_quarter_date_passes_extraction() -> None:
    """GEV backlog 类财报数据常写成 Q3 2026，必须能通过校验。"""
    result = parse_extraction(
        _payload(
            value=176.0,
            unit="$B",
            asOf="Q3 2026",
            sourceUrl="https://example.com/gev",
            quote="GE Vernova backlog reached $176 billion in the third quarter",
            confidence=0.7,
        ),
        "gev_backlog",
        TODAY,
    )
    assert result.found
    assert result.as_of == date(2026, 9, 30)


# ---- CoreWeave 两笔 2031 债的区分 ----
# 9.0% 那笔有 RegS / 144A 两个 CUSIP（USU2069EAB66 / US21873SAC26），都要认；
# 9.75% 那笔（US21873SAG3）必须拒。


def test_coreweave_accepts_regs_cusip() -> None:
    result = parse_extraction(
        _payload(quote="CoreWeave 9% Feb 2031 bond (USU2069EAB66) yielded 15.8%"),
        "coreweave_ytm",
        TODAY,
    )
    assert result.found


def test_coreweave_accepts_144a_cusip() -> None:
    result = parse_extraction(
        _payload(quote="CoreWeave 9% notes due 1 Feb 2031, CUSIP US21873SAC26, yield 15.8%"),
        "coreweave_ytm",
        TODAY,
    )
    assert result.found


def test_coreweave_rejects_975_cusip() -> None:
    result = parse_extraction(
        _payload(quote="CoreWeave 9.75% notes CUSIP 21873SAG3 yielded 16.32%"),
        "coreweave_ytm",
        TODAY,
    )
    assert not result.found
    assert result.rejection is not None and "9.75%" in result.rejection


def test_search_queries_are_targeted() -> None:
    """查询词决定了搜到的是哪一篇；这里钉住几个关键约束。"""
    from app.domain.metric_codes import METRICS

    assert "9%" in METRICS["coreweave_ytm"].query
    assert "commercial" in METRICS["ex_frontier_order_growth"].query
    assert METRICS["cloud_operating_margin"].display_name.startswith("AWS")
    assert "residual" in METRICS["pjm_capacity_price"].query
    assert METRICS["cloud_operating_margin"].anchor_terms


# ---- 身份词可来自 URL / 页面正文 ----


def test_identity_resolved_by_cusip_in_url() -> None:
    """债券页引文常常只有 `Yield: 15.58%`，标的身份写在 URL 的 CUSIP 里。"""
    evidence = [
        Evidence(
            index=1,
            title="CoreWeave 9% Feb 2031 USD Bond | USU2069EAB66",
            url="https://bondfish.com/en/bonds/USU2069EAB66",
            content="CoreWeave 9% Feb 2031 USD Bond. Yield: 15.58%",
        )
    ]
    result = parse_extraction(
        {
            "found": True, "value": 15.58, "unit": "%", "asOf": "2026-12-08",
            "sourceUrl": "https://bondfish.com/en/bonds/USU2069EAB66",
            "quote": "Yield: 15.58%", "confidence": 0.85,
        },
        "coreweave_ytm",
        TODAY,
        evidence,
    )
    assert result.found, result.rejection


def test_identity_resolved_by_page_content() -> None:
    """AWS 分部利润率在表格里，引文只是 `Sep 30, 2026 37.81 …`，身份在表头。"""
    evidence = [
        Evidence(
            index=1,
            title="Amazon.com (AMZN) Operating Margin by Segment",
            url="https://stockanalysis.com/stocks/amzn/metrics/operating-margin-by-segment/",
            content="AWS segment operating margin. Sep 30, 2026 37.81 8.17 3.28",
        )
    ]
    result = parse_extraction(
        {
            "found": True, "value": 37.81, "unit": "%", "asOf": "2026-09-30",
            "sourceUrl": "https://stockanalysis.com/stocks/amzn/metrics/operating-margin-by-segment/",
            "quote": "Sep 30, 2026 37.81 8.17 3.28", "confidence": 0.8,
        },
        "cloud_operating_margin",
        TODAY,
        evidence,
    )
    assert result.found, result.rejection


def test_reject_term_in_url_is_caught() -> None:
    """别的债的 CUSIP 出现在 URL 里，即使引文没写也必须拒。"""
    evidence = [
        Evidence(
            index=1,
            title="CoreWeave 9.75% notes",
            url="https://example.com/bond/21873SAG3",
            content="CoreWeave 9.75% notes yielded 16.32%",
        )
    ]
    result = parse_extraction(
        {
            "found": True, "value": 16.32, "unit": "%", "asOf": "2026-12-08",
            "sourceUrl": "https://example.com/bond/21873SAG3",
            "quote": "yielded 16.32% to maturity", "confidence": 0.8,
        },
        "coreweave_ytm",
        TODAY,
        evidence,
    )
    assert not result.found
    assert result.rejection is not None and "rejected_term" in result.rejection


def test_identity_missing_when_nothing_matches() -> None:
    evidence = [
        Evidence(index=1, title="Unrelated", url="https://x.example/a", content="Nothing relevant here.")
    ]
    result = parse_extraction(
        {
            "found": True, "value": 15.8, "unit": "%", "asOf": "2026-12-08",
            "sourceUrl": "https://x.example/a",
            "quote": "the note yielded 15.8% yesterday", "confidence": 0.8,
        },
        "coreweave_ytm",
        TODAY,
        evidence,
    )
    assert not result.found
    assert result.rejection == "identity_term_missing"
