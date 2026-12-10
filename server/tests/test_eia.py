from __future__ import annotations

import io
from datetime import date

import openpyxl
import pytest

from app.sources.eia import (
    MonthlyNet,
    build_metric,
    compute_monthly_net,
    newest_published_url,
    strip_comments,
)

PAGE_SAMPLE = """
<h3>2026</h3>
<table>
  <!--<tr>
    <td>December 2026</td>
    <td><a href="/electricity/data/eia860m/xls/december_generator2026.xlsx">XLS</a></td>
  </tr>
  <tr>
    <td>November 2026</td>
    <td><a href="/electricity/data/eia860m/archive/xls/november_generator2026.xlsx">XLS</a></td>
  </tr>-->
  <tr>
    <td>October 2026</td>
    <td><a href="/electricity/data/eia860m/xls/october_generator2026.xlsx">XLS</a></td>
  </tr>
  <tr>
    <td>September 2026</td>
    <td><a href="/electricity/data/eia860m/archive/xls/september_generator2026.xlsx">XLS</a></td>
  </tr>
</table>
<h3>2025</h3>
<a href="/electricity/data/eia860m/archive/xls/december_generator2025.xlsx">XLS</a>
"""


def test_strip_comments_removes_placeholder_rows() -> None:
    cleaned = strip_comments(PAGE_SAMPLE)
    assert "december_generator2026" not in cleaned
    assert "october_generator2026" in cleaned


def test_newest_published_url_skips_commented_months() -> None:
    """11、12 月还是注释占位（未发布），必须选 10 月而不是 12 月。"""
    url = newest_published_url(PAGE_SAMPLE)
    assert url == "https://www.eia.gov/electricity/data/eia860m/xls/october_generator2026.xlsx"


def test_newest_published_url_handles_empty_page() -> None:
    assert newest_published_url("") is None
    assert newest_published_url("<html>no links</html>") is None


def test_newest_published_url_ignores_unknown_month_names() -> None:
    page = '<a href="/electricity/data/eia860m/xls/notamonth_generator2026.xlsx">x</a>'
    assert newest_published_url(page) is None


# ---- 工作簿解析 ----


def _row(width: int, **cells: object) -> list:
    row = [None] * width
    for index, value in cells.items():
        row[int(index)] = value
    return row


def build_workbook(operating: list[dict], retired: list[dict]) -> "openpyxl.Workbook":
    wb = openpyxl.Workbook()
    ws = wb.active
    ws.title = "Operating"
    ws.append(["Inventory of Operating Generators as of October 2026"] + [None] * 20)
    ws.append([None] * 21)
    header = _row(20, **{"0": "Entity ID"})
    header[12] = "Nameplate Capacity (MW)"
    header[18] = "Operating Month"
    header[19] = "Operating Year"
    ws.append(header)
    for item in operating:
        ws.append(_row(20, **{
            "0": 1, "12": item["mw"], "18": item["month"], "19": item["year"],
        }))

    rs = wb.create_sheet("Retired")
    rs.append(["Inventory of Retired Generators"] + [None] * 21)
    rs.append([None] * 22)
    rheader = _row(22, **{"0": "Entity ID"})
    rheader[12] = "Nameplate Capacity (MW)"
    rheader[20] = "Retirement Month"
    rheader[21] = "Retirement Year"
    rs.append(rheader)
    for item in retired:
        rs.append(_row(22, **{
            "0": 1, "12": item["mw"], "20": item["month"], "21": item["year"],
        }))
    return wb


def _net_for(operating: list[dict], retired: list[dict]) -> MonthlyNet | None:
    return compute_monthly_net(build_workbook(operating, retired))


def test_net_additions_subtracts_retirements() -> None:
    net = _net_for(
        operating=[
            {"year": 2026, "month": 10, "mw": 500},
            {"year": 2026, "month": 10, "mw": 300},
            {"year": 2026, "month": 10, "mw": 200},
        ],
        retired=[{"year": 2026, "month": 10, "mw": 400}],
    )
    assert net is not None
    assert net.added_mw == pytest.approx(1000.0)
    assert net.retired_mw == pytest.approx(400.0)
    assert net.net_gw == pytest.approx(0.6)
    assert net.added_units == 3
    assert net.retired_units == 1
    assert net.month_end == date(2026, 10, 31)


def test_uses_latest_operating_month() -> None:
    net = _net_for(
        operating=[
            {"year": 2026, "month": 9, "mw": 9999},
            {"year": 2026, "month": 10, "mw": 100},
        ],
        retired=[],
    )
    assert net is not None
    assert (net.year, net.month) == (2026, 10)
    assert net.net_gw == pytest.approx(0.1)


def test_retirements_from_other_months_are_ignored() -> None:
    net = _net_for(
        operating=[{"year": 2026, "month": 10, "mw": 1000}],
        retired=[
            {"year": 2026, "month": 10, "mw": 250},
            {"year": 2026, "month": 9, "mw": 5000},
        ],
    )
    assert net is not None
    assert net.retired_mw == pytest.approx(250.0)
    assert net.net_gw == pytest.approx(0.75)


def test_missing_retired_sheet_still_computes_additions() -> None:
    wb = build_workbook(operating=[{"year": 2026, "month": 10, "mw": 700}], retired=[])
    del wb["Retired"]
    net = compute_monthly_net(wb)
    assert net is not None
    assert net.net_gw == pytest.approx(0.7)
    assert net.retired_units == 0


def test_december_month_end_is_31st() -> None:
    net = _net_for(operating=[{"year": 2026, "month": 12, "mw": 100}], retired=[])
    assert net is not None
    assert net.month_end == date(2026, 12, 31)


# ---- 指标构造 ----


def test_metric_unit_and_provenance() -> None:
    net = MonthlyNet(year=2026, month=10, added_mw=5500, retired_mw=200, added_units=58, retired_units=3)
    metric = build_metric(net, "https://www.eia.gov/x.xlsx")
    assert metric.unit == "GW"
    assert metric.value == pytest.approx(5.3)
    assert metric.as_of == date(2026, 10, 31)
    assert metric.provenance is not None
    assert metric.provenance.url.startswith("https://")
    assert metric.method == "auto"
    assert "58 units added / 3 retired" in (metric.note or "")


def test_negative_net_is_floored_and_recorded() -> None:
    """净新增为负时按 0 记（注册表下限 0），但备注要写清真实差额。"""
    net = MonthlyNet(year=2026, month=10, added_mw=100, retired_mw=900, added_units=1, retired_units=5)
    metric = build_metric(net, "https://www.eia.gov/x.xlsx")
    assert metric.value == 0.0
    assert "floored" in (metric.note or "")
    assert "-0.80" in (metric.note or "")


# ---- 表结构漂移的诊断 ----


def _drifted_workbook() -> "openpyxl.Workbook":
    """列名被改掉的工作簿：表头还在，但容量列不见了。"""
    wb = openpyxl.Workbook()
    ws = wb.active
    ws.title = "Operating"
    ws.append(["Inventory of Operating Generators"] + [None] * 20)
    ws.append([None] * 21)
    header = _row(20, **{"0": "Entity ID"})
    header[12] = "Capacity (MW)"          # 原为 Nameplate Capacity (MW)
    header[18] = "Operating Month"
    header[19] = "Operating Year"
    ws.append(header)
    ws.append(_row(20, **{"0": 1, "12": 500, "18": 10, "19": 2026}))
    return wb


def test_schema_drift_is_reported_not_silently_empty() -> None:
    from app.sources.eia import _compute_with_reason

    net, reason = _compute_with_reason(_drifted_workbook())
    assert net is None
    assert reason is not None
    assert reason.startswith("eia_schema_drift")
    assert "Nameplate Capacity (MW)" in reason


def test_missing_operating_sheet_is_reported() -> None:
    from app.sources.eia import _compute_with_reason

    wb = openpyxl.Workbook()
    wb.active.title = "Something Else"
    net, reason = _compute_with_reason(wb)
    assert net is None
    assert reason == "eia_no_operating_sheet"
