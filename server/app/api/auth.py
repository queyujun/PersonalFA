from __future__ import annotations

import hashlib
import hmac
import time
from collections import defaultdict, deque

from fastapi import Header, HTTPException, Request


def token_digest(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def _matches(token: str | None, expected_sha256: str) -> bool:
    if not token or not expected_sha256:
        return False
    return hmac.compare_digest(token_digest(token), expected_sha256.lower())


def _bearer(authorization: str | None) -> str | None:
    if not authorization:
        return None
    scheme, _, value = authorization.partition(" ")
    if scheme.lower() != "bearer" or not value:
        return None
    return value.strip()


class RateLimiter:
    """Single-process limiter; deliberately one uvicorn worker."""

    def __init__(self, per_minute: int, per_day: int):
        self.per_minute = per_minute
        self.per_day = per_day
        self._events: dict[str, deque[float]] = defaultdict(deque)

    def allow(self, key: str) -> bool:
        now = time.monotonic()
        events = self._events[key]
        while events and now - events[0] > 86_400:
            events.popleft()
        if len(events) >= self.per_day:
            return False
        recent = sum(1 for t in events if now - t <= 60)
        if recent >= self.per_minute:
            return False
        events.append(now)
        return True


async def require_app(
    request: Request,
    authorization: str | None = Header(default=None),
) -> None:
    if request.query_params.get("token"):
        raise HTTPException(status_code=401, detail="token must be sent in Authorization header")
    settings = request.app.state.settings
    if not settings.has_app_token:
        raise HTTPException(status_code=503, detail="server token is not configured")
    token = _bearer(authorization)
    if not _matches(token, settings.app_token_sha256):
        raise HTTPException(status_code=401, detail="invalid token")
    if not request.app.state.limiter.allow("app"):
        raise HTTPException(status_code=429, detail="rate limited")


async def require_admin(
    request: Request,
    authorization: str | None = Header(default=None),
) -> None:
    if request.query_params.get("token"):
        raise HTTPException(status_code=401, detail="token must be sent in Authorization header")
    settings = request.app.state.settings
    if not settings.has_admin_token:
        raise HTTPException(status_code=503, detail="admin token is not configured")
    token = _bearer(authorization)
    if not _matches(token, settings.admin_token_sha256):
        raise HTTPException(status_code=403, detail="invalid admin token")
