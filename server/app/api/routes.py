from __future__ import annotations

import uuid
from datetime import datetime

from fastapi import APIRouter, BackgroundTasks, Depends, Header, Request
from fastapi.responses import JSONResponse, Response

from app.api.auth import require_admin, require_app
from app.domain.models import SnapshotDoc
from app.pipeline.run import Pipeline

router = APIRouter(prefix="/api/capex/v1")
admin_router = APIRouter(prefix="/api/capex/v1/admin")


def _etag(value: str) -> str:
    return f'"{value}"'


@router.get("/snapshots/latest")
def latest(
    request: Request,
    if_none_match: str | None = Header(default=None, alias="If-None-Match"),
    _: None = Depends(require_app),
) -> Response:
    row = request.app.state.db.latest()
    if row is None:
        return JSONResponse(status_code=404, content={"error": {"code": "snapshot_not_found", "message": "no snapshot"}})
    etag = _etag(row["etag"])
    if if_none_match and (if_none_match == "*" or if_none_match.strip() == etag):
        return Response(status_code=304, headers={"ETag": etag})
    doc = SnapshotDoc.model_validate_json(row["payload_json"])
    return JSONResponse(
        content=doc.model_dump(mode="json", by_alias=True),
        headers={
            "ETag": etag,
            "X-Capex-Schema-Version": str(doc.schema_version),
            "X-Snapshot-As-Of": doc.as_of.isoformat(),
            "Cache-Control": "no-store",
        },
    )


@router.get("/snapshots")
def history(
    request: Request,
    limit: int = 30,
    _: None = Depends(require_app),
) -> list[dict]:
    rows = request.app.state.db.history(limit)
    return [
        {
            "snapshotId": r["id"],
            "asOf": r["as_of"],
            "generatedAt": r["generated_at"],
            "status": r["status"],
            "etag": r["etag"],
        }
        for r in rows
    ]


@router.get("/snapshots/{snapshot_id}")
def snapshot(
    snapshot_id: str,
    request: Request,
    _: None = Depends(require_app),
) -> Response:
    row = request.app.state.db.get(snapshot_id)
    if row is None:
        return JSONResponse(status_code=404, content={"error": {"code": "snapshot_not_found", "message": "not found"}})
    doc = SnapshotDoc.model_validate_json(row["payload_json"])
    return JSONResponse(content=doc.model_dump(mode="json", by_alias=True))


@router.get("/status")
def status(request: Request, _: None = Depends(require_app)) -> dict:
    db = request.app.state.db
    settings = request.app.state.settings
    latest = db.latest()
    run = db.latest_run()
    today = datetime.now().date()
    usage = db.usage_summary(today)
    return {
        "latestSnapshot": latest["id"] if latest else None,
        "latestAsOf": latest["as_of"] if latest else None,
        "latestGeneratedAt": latest["generated_at"] if latest else None,
        "lastRun": dict(run) if run else None,
        "usage": usage,
        "quota": {
            "dailyCap": settings.tavily_daily_cap,
            "monthlyCap": settings.tavily_monthly_cap,
            "monthlyUsed": db.monthly_search_credits(today),
        },
        "capabilities": {
            "search": bool(settings.tavily_api_key),
            "ai": bool(settings.deepseek_api_key),
        },
    }


@admin_router.post("/refresh")
async def admin_refresh(
    request: Request,
    background: BackgroundTasks,
    x_confirm: str | None = Header(default=None, alias="X-Confirm"),
    _: None = Depends(require_admin),
) -> Response:
    if x_confirm != "yes":
        return JSONResponse(
            status_code=400,
            content={"error": {"code": "bad_request", "message": "X-Confirm: yes required"}},
        )
    settings = request.app.state.settings
    db = request.app.state.db

    async def run() -> None:
        await Pipeline(settings, db).run(force=True)

    background.add_task(run)
    return JSONResponse(
        status_code=202,
        content={"status": "accepted", "requestId": uuid.uuid4().hex},
    )
