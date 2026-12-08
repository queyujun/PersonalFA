from __future__ import annotations

from app.sources.fred import parse_last_value
from app.sources.openrouter import parse_pricing
from app.sources.tencent import parse_last_close


def test_fred_skips_holiday_and_uses_last_value() -> None:
    csv = "observation_date,DGS10\n2026-12-04,5.10\n2026-12-05,.\n2026-12-07,5.07\n"
    value, day = parse_last_value(csv)
    assert value == 5.07
    assert day.isoformat() == "2026-12-07"


def test_tencent_parses_qfqday_close() -> None:
    payload = {
        "data": {
            "usCRWV.AM": {
                "qfqday": [
                    ["2026-12-04", "50.00", "51.20", "52.00", "49.00", "1"],
                    ["2026-12-05", "51.00", "52.68", "53.00", "50.00", "1"],
                ]
            }
        }
    }
    value, day = parse_last_close(payload, "usCRWV.AM")
    assert value == 52.68
    assert day.isoformat() == "2026-12-05"


def test_openrouter_median_excludes_free_models() -> None:
    payload = {
        "data": [
            {"pricing": {"prompt": "0.000001", "completion": "0.000002"}},
            {"pricing": {"prompt": "0.000002", "completion": "0.000004"}},
            {"pricing": {"prompt": "0", "completion": "0"}},
        ]
    }
    value, count = parse_pricing(payload)
    assert count == 2
    assert value == 2.25
