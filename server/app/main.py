from __future__ import annotations

import uuid

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException

from app.api.auth import RateLimiter
from app.api.routes import admin_router, router
from app.config import Settings
from app.store.db import Database


_STATUS_CODES = {
    400: "bad_request",
    401: "unauthorized",
    403: "forbidden",
    404: "snapshot_not_found",
    405: "method_not_allowed",
    429: "rate_limited",
    500: "internal_error",
    503: "unavailable",
}


def create_app(settings: Settings | None = None, db: Database | None = None) -> FastAPI:
    settings = settings or Settings()
    settings.prepare_dirs()
    database = db or Database(settings.db_path)
    database.init()

    app = FastAPI(
        title="PFA capex service",
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
    )
    app.state.settings = settings
    app.state.db = database
    app.state.limiter = RateLimiter(settings.app_rate_per_minute, settings.app_rate_per_day)

    @app.exception_handler(StarletteHTTPException)
    async def http_error(request: Request, exc: StarletteHTTPException) -> JSONResponse:
        return JSONResponse(
            status_code=exc.status_code,
            content={
                "error": {
                    "code": _STATUS_CODES.get(exc.status_code, "error"),
                    "message": str(exc.detail),
                    "requestId": uuid.uuid4().hex,
                }
            },
        )

    @app.exception_handler(RequestValidationError)
    async def validation_error(request: Request, exc: RequestValidationError) -> JSONResponse:
        return JSONResponse(
            status_code=400,
            content={
                "error": {
                    "code": "bad_request",
                    "message": "invalid request",
                    "requestId": uuid.uuid4().hex,
                }
            },
        )

    @app.get("/healthz")
    def healthz() -> dict[str, str]:
        return {"status": "ok"}

    @app.get("/readyz")
    def readyz() -> JSONResponse:
        try:
            with database.connect() as conn:
                conn.execute("SELECT 1").fetchone()
        except Exception:  # noqa: BLE001
            return JSONResponse(status_code=503, content={"status": "db_unavailable"})
        return JSONResponse(content={"status": "ready"})

    app.include_router(router)
    app.include_router(admin_router)
    return app


app = create_app()
