from __future__ import annotations

from datetime import date

import httpx

from app.config import Settings
from app.domain.models import Metric, Provenance
from app.sources.base import SourceResult, Timer, now_utc

TENCENT_SERIES: dict[str, str] = {
    "crwv": "usCRWV.AM",
    "orcl": "usORCL.AM",
    "hyg": "usHYG.AM",
    "obdc": "usOBDC.AM",
    "arcc": "usARCC.AM",
}


def parse_last_close(payload: dict, symbol: str) -> tuple[float, date] | None:
    node = (payload.get("data") or {}).get(symbol) or {}
    rows = node.get("qfqday") or node.get("day") or []
    last = None
    for row in rows:
        if len(row) < 3:
            continue
        try:
            day = date.fromisoformat(str(row[0]))
            close = float(row[2])
        except (ValueError, TypeError):
            continue
        if close > 0:
            last = (close, day)
    return last


async def fetch_tencent(client: httpx.AsyncClient, settings: Settings) -> SourceResult:
    timer = Timer()
    metrics: dict[str, Metric] = {}
    errors: list[str] = []
    for code, symbol in TENCENT_SERIES.items():
        url = (
            "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get"
            f"?param={symbol},day,,,10,qfq"
        )
        try:
            response = await client.get(url, headers={"Accept": "application/json"})
            response.raise_for_status()
            parsed = parse_last_close(response.json(), symbol)
            if parsed is None:
                errors.append(f"tencent_parse_empty:{symbol}")
                continue
            value, day = parsed
            metrics[code] = Metric(
                value=value,
                unit="$",
                as_of=day,
                source=f"Tencent {symbol}",
                method="auto",
                confidence=1.0,
                provenance=Provenance(
                    kind="official",
                    url=url.split("?")[0],
                    retrieved_at=now_utc(),
                ),
            )
        except (httpx.HTTPError, ValueError, TypeError) as exc:
            errors.append(f"tencent_error:{symbol}:{type(exc).__name__}")
    return SourceResult(
        id="tencent",
        ok=len(metrics) == len(TENCENT_SERIES),
        metrics=metrics,
        latency_ms=timer.elapsed_ms,
        error="; ".join(errors) or None,
    )
