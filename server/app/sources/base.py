from __future__ import annotations

import time
from dataclasses import dataclass, field
from datetime import datetime, timezone

from app.domain.models import Metric


@dataclass(frozen=True)
class SourceResult:
    id: str
    ok: bool
    metrics: dict[str, Metric] = field(default_factory=dict)
    latency_ms: int = 0
    error: str | None = None


def now_utc() -> datetime:
    return datetime.now(timezone.utc)


class Timer:
    def __init__(self) -> None:
        self.started = time.monotonic()

    @property
    def elapsed_ms(self) -> int:
        return int((time.monotonic() - self.started) * 1000)
