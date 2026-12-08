from __future__ import annotations

import re
from pathlib import Path

from app.domain.metric_codes import AUTO_CODES, METRICS, SEARCH_CODES


def test_registry_matches_android_metric_codes() -> None:
    root = Path(__file__).resolve().parents[2]
    kotlin = (root / "app/src/main/java/com/yingjing/pfa/domain/model/Capex.kt").read_text(encoding="utf-8")
    block = re.search(r"object CapexMetricCodes \{(.*?)\n\}", kotlin, re.S)
    assert block is not None
    codes = set(re.findall(r'const val [A-Z0-9_]+ = "([a-z0-9_]+)"', block.group(1)))
    assert codes == set(AUTO_CODES) | set(SEARCH_CODES)


def test_units_are_app_compatible() -> None:
    expected = {
        "dgs10": "%", "baa10y": "%", "hy_oas": "%", "ig_oas": "%",
        "crwv": "$", "orcl": "$", "hyg": "$", "obdc": "$", "arcc": "$",
        "token_median": "$/1M", "token_models": "个",
        "coreweave_ytm": "%", "cloud_operating_margin": "%",
        "ex_frontier_order_growth": "%", "pjm_capacity_price": "$/MW-day",
        "gev_backlog": "$B", "eia_monthly_additions": "GW",
    }
    assert {code: spec.unit for code, spec in METRICS.items()} == expected


def test_search_queries_stay_short() -> None:
    """DuckDuckGo 会用 HTTP 202 拒绝过长的查询（实测超过约 7 个词即被拦）。

    查询模板一旦变长，整个搜索阶段当天就白跑，因此在这里钉住上限。
    """
    too_long = {
        code: spec.query
        for code, spec in METRICS.items()
        if spec.searchable and len(spec.query.split()) > 7
    }
    assert not too_long, f"queries too long for DDG: {too_long}"
