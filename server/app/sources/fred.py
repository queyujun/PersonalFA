from __future__ import annotations

import asyncio
from datetime import date

import httpx

from app.config import Settings
from app.domain.models import Metric, Provenance
from app.sources.base import SourceResult, Timer, now_utc

FRED_SERIES: dict[str, str] = {
    "dgs10": "DGS10",
    "baa10y": "BAA10Y",
    "hy_oas": "BAMLH0A0HYM2",
    "ig_oas": "BAMLC0A0CM",
}


def parse_last_value(csv_text: str) -> tuple[float, date] | None:
    """FRED CSV: observation_date,value; holidays/empty are '.'."""
    last: tuple[float, date] | None = None
    for line in csv_text.splitlines()[1:]:
        cols = [c.strip() for c in line.split(",")]
        if len(cols) < 2 or not cols[1] or cols[1] == ".":
            continue
        try:
            day = date.fromisoformat(cols[0])
            value = float(cols[1])
        except ValueError:
            continue
        if value == value and value not in (float("inf"), float("-inf")):
            last = (value, day)
    return last


async def fetch_fred(client: httpx.AsyncClient, settings: Settings) -> SourceResult:
    timer = Timer()
    results = await asyncio.gather(
        *(_fetch_one(client, code, series_id) for code, series_id in FRED_SERIES.items())
    )
    metrics: dict[str, Metric] = {}
    errors: list[str] = []
    for code, metric, error in results:
        if metric is not None:
            metrics[code] = metric
        if error is not None:
            errors.append(error)
    return SourceResult(
        id="fred",
        ok=len(metrics) == len(FRED_SERIES),
        metrics=metrics,
        latency_ms=timer.elapsed_ms,
        error="; ".join(errors) or None,
    )


async def _fetch_one(
    client: httpx.AsyncClient,
    code: str,
    series_id: str,
) -> tuple[str, Metric | None, str | None]:
    url = f"https://fred.stlouisfed.org/graph/fredgraph.csv?id={series_id}"
    try:
        response = await client.get(url, headers={"Accept": "text/csv"})
        response.raise_for_status()
        parsed = parse_last_value(response.text)
        if parsed is None:
            return code, None, f"fred_parse_empty:{series_id}"
        value, day = parsed
        return code, Metric(
            value=value,
            unit="%",
            as_of=day,
            source=f"FRED {series_id}",
            method="auto",
            confidence=1.0,
            provenance=Provenance(
                kind="official",
                url=f"https://fred.stlouisfed.org/series/{series_id}",
                retrieved_at=now_utc(),
            ),
        ), None
    except (httpx.HTTPError, ValueError) as exc:
        kind = "http" if isinstance(exc, httpx.HTTPError) else "parse"
        return code, None, f"fred_{kind}_error:{series_id}:{type(exc).__name__}"
