from __future__ import annotations

from dataclasses import dataclass

UNIT_PERCENT = "%"
UNIT_USD = "$"
UNIT_USD_PER_MILLION = "$/1M"
UNIT_USD_PER_MW_DAY = "$/MW-day"
UNIT_BILLION_USD = "$B"
UNIT_GW = "GW"
UNIT_COUNT = "个"

LAYERS = ("commercialization", "financing", "token", "power")


@dataclass(frozen=True)
class MetricSpec:
    code: str
    layer: str
    unit: str
    freshness_days: int
    min_value: float
    max_value: float
    display_name: str
    searchable: bool = False
    query: str = ""
    search_interval_days: int = 0
    identity_terms: tuple[str, ...] = ()
    reject_terms: tuple[str, ...] = ()


METRICS: dict[str, MetricSpec] = {
    # Deterministic daily sources.
    "dgs10": MetricSpec("dgs10", "financing", UNIT_PERCENT, 3, -5, 25, "US 10Y Treasury yield"),
    "baa10y": MetricSpec("baa10y", "financing", UNIT_PERCENT, 7, -5, 15, "Baa minus 10Y spread"),
    "hy_oas": MetricSpec("hy_oas", "financing", UNIT_PERCENT, 7, 0, 25, "US high-yield OAS"),
    "ig_oas": MetricSpec("ig_oas", "financing", UNIT_PERCENT, 7, 0, 25, "US investment-grade OAS"),
    "crwv": MetricSpec("crwv", "financing", UNIT_USD, 4, 0, 100_000, "CoreWeave price"),
    "orcl": MetricSpec("orcl", "financing", UNIT_USD, 4, 0, 100_000, "Oracle price"),
    "hyg": MetricSpec("hyg", "financing", UNIT_USD, 4, 0, 10_000, "HYG price"),
    "obdc": MetricSpec("obdc", "financing", UNIT_USD, 4, 0, 10_000, "OBDC price"),
    "arcc": MetricSpec("arcc", "financing", UNIT_USD, 4, 0, 10_000, "ARCC price"),
    "token_median": MetricSpec("token_median", "token", UNIT_USD_PER_MILLION, 3, 0, 10_000, "OpenRouter paid-model median"),
    "token_models": MetricSpec("token_models", "token", UNIT_COUNT, 3, 0, 100_000, "OpenRouter paid model count"),
    # Search/manual fields; server may fill them in Phase 2.
    "coreweave_ytm": MetricSpec(
        "coreweave_ytm", "financing", UNIT_PERCENT, 30, 0, 100, "CoreWeave 2031 bond YTM",
        True, "CoreWeave 2031 notes yield to maturity", 3,
        ("9.0%", "2031", "USU2069EAB66"), ("9.75%",),
    ),
    "cloud_operating_margin": MetricSpec(
        "cloud_operating_margin", "commercialization", UNIT_PERCENT, 90, -100, 100,
        "Cloud operating margin", True,
        "AWS Azure Google Cloud segment operating margin quarter", 21,
    ),
    "ex_frontier_order_growth": MetricSpec(
        "ex_frontier_order_growth", "commercialization", UNIT_PERCENT, 90, -100, 1000,
        "Order growth excluding frontier labs", True,
        "commercial bookings growth excluding OpenAI Microsoft", 45,
        ("excluding", "ex-"), (),
    ),
    "pjm_capacity_price": MetricSpec(
        "pjm_capacity_price", "power", UNIT_USD_PER_MW_DAY, 60, 0, 100_000,
        "PJM capacity auction price", True,
        "PJM base residual auction clearing price $/MW-day", 30,
        ("clearing", "UCAP"), ("simulation", "uncapped"),
    ),
    "gev_backlog": MetricSpec(
        "gev_backlog", "power", UNIT_BILLION_USD, 90, 0, 1000,
        "GE Vernova backlog", True,
        "GE Vernova backlog billion quarter", 21,
    ),
    "eia_monthly_additions": MetricSpec(
        "eia_monthly_additions", "power", UNIT_GW, 45, 0, 1000,
        "EIA monthly capacity additions", True,
        "EIA-860M monthly capacity additions GW", 14,
        ("EIA", "GW"), (),
    ),
}

AUTO_CODES: tuple[str, ...] = (
    "dgs10", "baa10y", "hy_oas", "ig_oas",
    "crwv", "orcl", "hyg", "obdc", "arcc",
    "token_median", "token_models",
)

SEARCH_CODES: tuple[str, ...] = (
    "coreweave_ytm", "cloud_operating_margin", "ex_frontier_order_growth",
    "pjm_capacity_price", "gev_backlog", "eia_monthly_additions",
)


def metric_spec(code: str) -> MetricSpec:
    try:
        return METRICS[code]
    except KeyError as exc:
        raise ValueError(f"unknown metric code: {code}") from exc
