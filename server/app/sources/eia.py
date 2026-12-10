from __future__ import annotations

import io
import re
from dataclasses import dataclass
from datetime import date, timedelta

import httpx

from app.config import Settings
from app.domain.models import Metric, Provenance, SnapshotDoc
from app.sources.base import SourceResult, Timer, now_utc

PAGE_URL = "https://www.eia.gov/electricity/data/eia860m/"
# EIA 按月发布，且自身有约两个月滞后；上次取到的月份还在 20 天内就不重复下载 14 MB。
REFRESH_DAYS = 20
DOWNLOAD_TIMEOUT = httpx.Timeout(180.0, connect=10.0)
MAX_XLSX_BYTES = 60 * 1024 * 1024

_MONTH_NAMES = (
    "january", "february", "march", "april", "may", "june",
    "july", "august", "september", "october", "november", "december",
)
_MONTHS = {name: i for i, name in enumerate(_MONTH_NAMES, start=1)}
_MONTH_TITLES = (
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
)

# 未发布的月份在页面里是被 HTML 注释掉的占位行，必须先剥掉注释再取链接。
_COMMENT = re.compile(r"<!--.*?-->", re.S)
_LINK = re.compile(
    r"""href=["'](/electricity/data/eia860m/(?:archive/)?xls/([a-z]+)_generator(\d{4})\.xlsx)["']""",
    re.I,
)


@dataclass(frozen=True)
class MonthlyNet:
    """某个月的新增/退役合计（MW）。"""

    year: int
    month: int
    added_mw: float
    retired_mw: float
    added_units: int
    retired_units: int

    @property
    def net_gw(self) -> float:
        return (self.added_mw - self.retired_mw) / 1000.0

    @property
    def month_end(self) -> date:
        if self.month == 12:
            return date(self.year, 12, 31)
        return date(self.year, self.month + 1, 1) - timedelta(days=1)

    @property
    def label(self) -> str:
        return f"{_MONTH_TITLES[self.month - 1]} {self.year}"


def strip_comments(html: str) -> str:
    return _COMMENT.sub(" ", html)


def newest_published_url(html: str) -> str | None:
    """页面里最新的**已发布**月份文件地址。

    页面用注释占位未来月份（例如 11、12 月），这些链接如果不剥掉就会 404/301。
    """
    best: tuple[tuple[int, int], str] | None = None
    for match in _LINK.finditer(strip_comments(html)):
        path, month_name, year = match.group(1), match.group(2).lower(), int(match.group(3))
        month = _MONTHS.get(month_name)
        if month is None:
            continue
        key = (year, month)
        if best is None or key > best[0]:
            best = (key, "https://www.eia.gov" + path)
    return best[1] if best else None


def _header_row(worksheet) -> int | None:
    """表头在第 3 行左右，用首列的 'Entity ID' 定位，避免写死行号。"""
    for index, row in enumerate(worksheet.iter_rows(min_row=1, max_row=8, values_only=True), start=1):
        if row and row[0] == "Entity ID":
            return index
    return None


def _column(header: list, name: str) -> int | None:
    for index, value in enumerate(header):
        if value is not None and str(value).strip().lower() == name.lower():
            return index
    return None


def _totals(worksheet, month_col: str, year_col: str) -> dict[tuple[int, int], float]:
    """按「投运年/月」或「退役年/月」汇总铭牌容量（MW）。"""
    header_index = _header_row(worksheet)
    if header_index is None:
        return {}
    rows = worksheet.iter_rows(min_row=header_index, values_only=True)
    header = list(next(rows, []) or [])
    capacity_col = _column(header, "Nameplate Capacity (MW)")
    month_index = _column(header, month_col)
    year_index = _column(header, year_col)
    if capacity_col is None or month_index is None or year_index is None:
        return {}

    totals: dict[tuple[int, int], float] = {}
    for row in rows:
        if not row or len(row) <= max(capacity_col, month_index, year_index):
            continue
        try:
            year = int(row[year_index])
            month = int(row[month_index])
            capacity = float(row[capacity_col] or 0)
        except (TypeError, ValueError):
            continue
        if not (1 <= month <= 12) or not (1900 <= year <= 2200):
            continue
        totals[(year, month)] = totals.get((year, month), 0.0) + capacity
    return totals


def _counts(worksheet, month_col: str, year_col: str) -> dict[tuple[int, int], int]:
    header_index = _header_row(worksheet)
    if header_index is None:
        return {}
    rows = worksheet.iter_rows(min_row=header_index, values_only=True)
    header = list(next(rows, []) or [])
    month_index = _column(header, month_col)
    year_index = _column(header, year_col)
    if month_index is None or year_index is None:
        return {}
    counts: dict[tuple[int, int], int] = {}
    for row in rows:
        if not row or len(row) <= max(month_index, year_index):
            continue
        try:
            year = int(row[year_index])
            month = int(row[month_index])
        except (TypeError, ValueError):
            continue
        if not (1 <= month <= 12) or not (1900 <= year <= 2200):
            continue
        counts[(year, month)] = counts.get((year, month), 0) + 1
    return counts


def compute_monthly_net(workbook) -> MonthlyNet | None:
    """取 Operating 表里最新的一个投运月份，算该月「新增 − 退役」。"""
    net, _ = _compute_with_reason(workbook)
    return net


def _compute_with_reason(workbook) -> tuple[MonthlyNet | None, str | None]:
    """解析并给出失败原因，供上游区分「表结构变了」与「下载失败」。"""
    if "Operating" not in workbook.sheetnames:
        return None, "eia_no_operating_sheet"
    operating = workbook["Operating"]

    added = _totals(operating, "Operating Month", "Operating Year")
    if not added:
        return None, _drift_reason(operating)
    year, month = max(added)

    retired_ws = workbook["Retired"] if "Retired" in workbook.sheetnames else None
    retired = _totals(retired_ws, "Retirement Month", "Retirement Year") if retired_ws else {}
    added_units = _counts(operating, "Operating Month", "Operating Year").get((year, month), 0)
    retired_units = _counts(retired_ws, "Retirement Month", "Retirement Year").get((year, month), 0) if retired_ws else 0

    return MonthlyNet(
        year=year,
        month=month,
        added_mw=added.get((year, month), 0.0),
        retired_mw=retired.get((year, month), 0.0),
        added_units=added_units,
        retired_units=retired_units,
    ), None


def _drift_reason(worksheet) -> str:
    """没有可用数据时判断是「列名变了」还是「就是没有行」。"""
    header_index = _header_row(worksheet)
    if header_index is None:
        return "eia_schema_drift:header"
    header = list(next(worksheet.iter_rows(min_row=header_index, values_only=True), []) or [])
    required = (
        ("Nameplate Capacity (MW)", "Operating Month", "Operating Year"),
        ("Nameplate Capacity (MW)", "Retirement Month", "Retirement Year"),
    )
    for group in required:
        if _column(header, group[0]) is None and "Retirement" in group[1]:
            continue  # Retired 表缺列不影响「新增」这条主路径
        for name in group:
            if _column(header, name) is None:
                return f"eia_schema_drift:{name}"
    return "eia_parse_empty"


def build_metric(net: MonthlyNet, source_url: str) -> Metric:
    # 注册表下限是 0；净新增为负（退役多于新增）时按 0 记，并在备注里写清真实差额。
    value = max(net.net_gw, 0.0)
    note = f"{net.added_units} units added / {net.retired_units} retired"
    if net.net_gw < 0:
        note += f" (net {net.net_gw:.2f} GW, floored at 0)"
    return Metric(
        value=round(value, 3),
        unit="GW",
        as_of=net.month_end,
        source=f"EIA-860M {net.label}",
        method="auto",
        confidence=1.0,
        stale=False,
        note=note,
        provenance=Provenance(kind="official", url=source_url, retrieved_at=now_utc()),
    )


async def fetch_eia(
    client: httpx.AsyncClient,
    settings: Settings,
    previous: SnapshotDoc | None = None,
    today: date | None = None,
) -> SourceResult:
    """EIA-860M：最新已发布月份的**净新增装机**（新增 − 退役），单位 GW。"""
    timer = Timer()
    today = today or date.today()

    prior = previous.metrics.get("eia_monthly_additions") if previous else None
    if prior is not None and (today - prior.as_of).days < REFRESH_DAYS:
        # 月度数据，没必要每天拉 14 MB；沿用旧值（merged 阶段会按新鲜度标 stale）。
        return SourceResult(id="eia", ok=True, metrics={}, latency_ms=timer.elapsed_ms)

    try:
        page = await client.get(PAGE_URL, headers={"Accept": "text/html"})
        page.raise_for_status()
        xlsx_url = newest_published_url(page.text)
        if xlsx_url is None:
            return SourceResult(
                id="eia", ok=False, latency_ms=timer.elapsed_ms, error="eia_no_published_file"
            )

        response = await client.get(xlsx_url, timeout=DOWNLOAD_TIMEOUT, headers={"Accept": "*/*"})
        response.raise_for_status()
        content = response.content
        if len(content) > MAX_XLSX_BYTES:
            return SourceResult(
                id="eia", ok=False, latency_ms=timer.elapsed_ms, error="eia_too_large"
            )

        net, reason = _parse_workbook(content)
        if net is None:
            return SourceResult(
                id="eia", ok=False, latency_ms=timer.elapsed_ms, error=reason or "eia_parse_error"
            )
        return SourceResult(
            id="eia",
            ok=True,
            metrics={"eia_monthly_additions": build_metric(net, xlsx_url)},
            latency_ms=timer.elapsed_ms,
        )
    except httpx.HTTPError as exc:
        return SourceResult(
            id="eia", ok=False, latency_ms=timer.elapsed_ms, error=f"eia_download_error:{type(exc).__name__}"
        )


def _parse_workbook(content: bytes) -> tuple[MonthlyNet | None, str | None]:
    """独立成函数，便于用内存里合成的工作簿做测试。"""
    try:
        import openpyxl

        workbook = openpyxl.load_workbook(io.BytesIO(content), read_only=True, data_only=True)
        try:
            return _compute_with_reason(workbook)
        finally:
            workbook.close()
    except Exception as exc:  # noqa: BLE001 - 解析库异常类型不稳定
        return None, f"eia_parse_error:{type(exc).__name__}"
