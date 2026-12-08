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
