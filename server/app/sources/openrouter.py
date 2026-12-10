from __future__ import annotations

from datetime import datetime, timezone
from statistics import median

import httpx

from app.config import Settings
from app.domain.models import Metric, Provenance
from app.sources.base import SourceResult, Timer, now_utc


def parse_pricing(payload: dict) -> tuple[float, int] | None:
    values: list[float] = []
    for model in payload.get("data", []):
        pricing = model.get("pricing") or {}
        try:
            prompt = float(pricing.get("prompt"))
            completion = float(pricing.get("completion"))
        except (TypeError, ValueError):
            continue
        if prompt <= 0 or completion <= 0:
            continue
        values.append((prompt + completion) * 1_000_000.0 / 2.0)
    if not values:
        return None
    return float(median(values)), len(values)


async def fetch_openrouter(client: httpx.AsyncClient, settings: Settings) -> SourceResult:
    timer = Timer()
    url = "https://openrouter.ai/api/v1/models"
    try:
        response = await client.get(url, headers={"Accept": "application/json"})
        response.raise_for_status()
        parsed = parse_pricing(response.json())
        if parsed is None:
            return SourceResult("openrouter", False, latency_ms=timer.elapsed_ms, error="openrouter_no_pricing")
        value, count = parsed
        day = datetime.now(timezone.utc).date()
        provenance = Provenance(
            kind="official",
            url="https://openrouter.ai/models",
            retrieved_at=now_utc(),
        )
        metrics = {
            "token_median": Metric(
                value=value,
                unit="$/1M",
                as_of=day,
                source="OpenRouter paid models",
                method="auto",
                confidence=1.0,
                provenance=provenance,
            ),
            "token_models": Metric(
                value=float(count),
                unit="个",
                as_of=day,
                source="OpenRouter paid models",
                method="auto",
                confidence=1.0,
                provenance=provenance,
            ),
        }
        return SourceResult("openrouter", True, metrics, timer.elapsed_ms)
    except (httpx.HTTPError, ValueError, TypeError) as exc:
        return SourceResult("openrouter", False, latency_ms=timer.elapsed_ms, error=f"openrouter_error:{type(exc).__name__}")
