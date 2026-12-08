from __future__ import annotations

import asyncio

import httpx

from app.config import Settings
from app.sources.base import SourceResult
from app.sources.fred import fetch_fred
from app.sources.openrouter import fetch_openrouter
from app.sources.tencent import fetch_tencent


async def fetch_official(settings: Settings) -> list[SourceResult]:
    """Run the deterministic sources in parallel; failures are per-source, never fatal."""
    timeout = httpx.Timeout(settings.http_timeout_seconds, connect=5.0)
    async with httpx.AsyncClient(
        timeout=timeout,
        headers={"User-Agent": settings.source_user_agent},
        follow_redirects=True,
    ) as client:
        return list(
            await asyncio.gather(
                fetch_fred(client, settings),
                fetch_tencent(client, settings),
                fetch_openrouter(client, settings),
            )
        )
