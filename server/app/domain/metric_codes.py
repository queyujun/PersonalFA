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
    # 源数据的更新周期（天）与发布滞后（天）。二者之和 = max_age_days，
    # 即「这个值最多可以有多旧」。用周期而不是固定天数，是因为年度拍卖和
    # 季度财报在两次发布之间本来就该保持不变——按固定天数判会把它们长期误标为陈旧。
    cadence_days: int
    publication_lag_days: int
    min_value: float
    max_value: float
    display_name: str
    searchable: bool = False
    query: str = ""
    search_interval_days: int = 0
    identity_terms: tuple[str, ...] = ()
    reject_terms: tuple[str, ...] = ()
    # 抓回整页后用来挑「相关段落」的关键词：整页正文往往以导航/菜单开头，
    # 目标数字在几千字之后，不裁剪的话提取阶段根本看不到。
    anchor_terms: tuple[str, ...] = ()

    @property
    def max_age_days(self) -> int:
        """超过这个年龄才判定为陈旧：一个周期 + 发布滞后。"""
        return self.cadence_days + self.publication_lag_days


METRICS: dict[str, MetricSpec] = {
    # Deterministic daily sources.
    "dgs10": MetricSpec("dgs10", "financing", UNIT_PERCENT, 1, 2, -5, 25, "US 10Y Treasury yield"),
    "baa10y": MetricSpec("baa10y", "financing", UNIT_PERCENT, 7, 2, -5, 15, "Baa minus 10Y spread"),
    "hy_oas": MetricSpec("hy_oas", "financing", UNIT_PERCENT, 7, 2, 0, 25, "US high-yield OAS"),
    "ig_oas": MetricSpec("ig_oas", "financing", UNIT_PERCENT, 7, 2, 0, 25, "US investment-grade OAS"),
    "crwv": MetricSpec("crwv", "financing", UNIT_USD, 1, 3, 0, 100_000, "CoreWeave price"),
    "orcl": MetricSpec("orcl", "financing", UNIT_USD, 1, 3, 0, 100_000, "Oracle price"),
    "hyg": MetricSpec("hyg", "financing", UNIT_USD, 1, 3, 0, 10_000, "HYG price"),
    "obdc": MetricSpec("obdc", "financing", UNIT_USD, 1, 3, 0, 10_000, "OBDC price"),
    "arcc": MetricSpec("arcc", "financing", UNIT_USD, 1, 3, 0, 10_000, "ARCC price"),
    "token_median": MetricSpec("token_median", "token", UNIT_USD_PER_MILLION, 1, 2, 0, 10_000, "OpenRouter paid-model median"),
    "token_models": MetricSpec("token_models", "token", UNIT_COUNT, 1, 2, 0, 100_000, "OpenRouter paid model count"),
    # Search/manual fields; server may fill them in Phase 2.
    # CoreWeave 有两笔 2031 债：9.0%（USU2069EAB66 / US21873SAC26，同一笔的 RegS 与 144A 号）
    # 与 9.75%（US21873SAG3）。只认前者；看到 9.75% 直接拒。
    "coreweave_ytm": MetricSpec(
        "coreweave_ytm", "financing", UNIT_PERCENT, 7, 23, 0, 100, "CoreWeave 2031 9.0% bond YTM",
        True, "CoreWeave 9% 2031 bond", 3,
        ("9.0%", "9%", "2031", "USU2069EAB66", "US21873SAC26"),
        ("9.75%", "21873SAG3"),
        ("yield", "ytm", "coupon", "maturity"),
    ),
    # 口径：只取 Amazon 财报里 AWS 分部的营业利润率（operating income / net sales）。
    # 三家加权平均不是任何一篇文章里的现成数字，自动抓不到；拆三个字段要改 App 契约（暂不做）。
    "cloud_operating_margin": MetricSpec(
        "cloud_operating_margin", "commercialization", UNIT_PERCENT, 92, 45, -100, 100,
        "AWS segment operating margin", True,
        "AWS segment operating margin", 21,
        ("AWS",), (),
        ("operating income", "operating margin", "segment", "net sales"),
    ),
    "ex_frontier_order_growth": MetricSpec(
        "ex_frontier_order_growth", "commercialization", UNIT_PERCENT, 92, 45, -100, 1000,
        "Microsoft commercial bookings growth excluding OpenAI", True,
        "Microsoft commercial bookings excluding OpenAI", 45,
        ("excluding", "ex-"), (),
        ("bookings", "excluding", "growth", "rose", "fell"),
    ),
    "pjm_capacity_price": MetricSpec(
        "pjm_capacity_price", "power", UNIT_USD_PER_MW_DAY, 365, 45, 0, 100_000,
        "PJM capacity auction price", True,
        "PJM base residual auction results", 30,
        # 报告原文写的是 "cleared at the cap"，只认 "clearing" 会漏；BRA 是通用缩写。
        ("clearing", "cleared", "UCAP", "BRA"), ("simulation", "uncapped"),
        ("clearing price", "MW-day", "auction", "RPM"),
    ),
    "gev_backlog": MetricSpec(
        "gev_backlog", "power", UNIT_BILLION_USD, 92, 45, 0, 1000,
        "GE Vernova backlog", True,
        "GE Vernova backlog", 21,
        (), (),
        ("backlog", "billion", "orders"),
    ),
    # 已改为确定性源（sources/eia.py 直接解析 EIA-860M 的 xlsx），不再走搜索抽取。
    "eia_monthly_additions": MetricSpec(
        "eia_monthly_additions", "power", UNIT_GW, 31, 60, 0, 1000,
        "EIA monthly net capacity additions", False,
        "", 0,
        ("EIA", "GW"), (),
        (),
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
