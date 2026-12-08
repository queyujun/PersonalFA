from __future__ import annotations

import argparse
import asyncio
import json
import sys
from datetime import datetime, timezone

import httpx

from app.config import Settings
from app.pipeline.plan import plan_searches
from app.pipeline.run import Pipeline
from app.store.db import Database


def _settings() -> Settings:
    settings = Settings()
    settings.prepare_dirs()
    return settings


async def _doctor() -> int:
    settings = _settings()
    db = Database(settings.db_path)
    db.init()
    checks = [
        ("fred", "https://fred.stlouisfed.org/graph/fredgraph.csv?id=DGS10", "get"),
        ("tencent", "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get?param=usCRWV.AM,day,,,5,qfq", "get"),
        ("openrouter", "https://openrouter.ai/api/v1/models", "get"),
        ("tavily", "https://api.tavily.com/", "get"),
        ("ddg", "https://lite.duckduckgo.com/lite/", "get"),
        ("deepseek", "https://api.deepseek.com/", "get"),
    ]
    today = datetime.now(timezone.utc).date()
    usage = db.usage_summary(today)
    print(json.dumps({
        "data_dir": str(settings.data_dir),
        "database": str(settings.db_path),
        "app_token": "configured" if settings.has_app_token else "MISSING",
        "admin_token": "configured" if settings.has_admin_token else "MISSING",
        "search_backend": settings.search_backend,
        "search_available": settings.has_search,
        "tavily_key": "configured" if settings.tavily_api_key else "missing",
        "deepseek_key": "configured" if settings.deepseek_api_key else "missing",
        "quota_today": {
            "calls": usage["tavily_calls"],
            "credits": usage["tavily_credits"],
            "daily_cap": settings.tavily_daily_cap,
            "monthly_used": db.monthly_search_credits(today),
            "monthly_cap": settings.tavily_monthly_cap,
        },
    }, ensure_ascii=False, indent=2))
    ok = True
    async with httpx.AsyncClient(
        timeout=httpx.Timeout(12.0, connect=5.0),
        headers={"User-Agent": settings.source_user_agent},
        follow_redirects=True,
    ) as client:
        for name, url, _ in checks:
            try:
                response = await client.get(url)
                # 401/403 只说明「可达但需要鉴权」，对连通性检查算通过。
                reachable = response.is_success or response.status_code in (401, 403, 405)
                status = "ok" if response.is_success else f"reachable_{response.status_code}"
                print(f"{name}: {status} bytes={len(response.content)}")
                ok = ok and reachable
            except httpx.HTTPError as exc:
                print(f"{name}: network_error {type(exc).__name__}")
                ok = False
    return 0 if ok else 1


async def _run(force: bool, dry_run: bool) -> int:
    settings = _settings()
    db = Database(settings.db_path)
    db.init()
    result = await Pipeline(settings, db).run(force=force, dry_run=dry_run)
    if result.doc is None:
        print(json.dumps({
            "skipped": result.skipped,
            "error": result.error,
            "search": _search_summary(result),
        }, ensure_ascii=False))
        return 0 if result.skipped else 1
    print(result.doc.model_dump_json(by_alias=True, indent=2))
    if result.search is not None:
        print("\n# search", json.dumps(_search_summary(result), ensure_ascii=False))
    return 0


def _search_summary(result) -> dict | None:
    if result.search is None:
        return None
    return {
        "calls": result.search.calls,
        "credits": result.search.credits,
        "errors": result.search.errors,
        "tasks": [
            {"code": t.code, "status": t.status, "reason": t.reason}
            for t in result.search.task_results
        ],
    }


def _plan() -> int:
    """只打印今天会搜哪些字段，不发请求、不耗额度。"""
    settings = _settings()
    db = Database(settings.db_path)
    db.init()
    today = datetime.now(timezone.utc).date()
    tasks = plan_searches(db.latest_doc(), db, today)
    print(json.dumps([
        {"code": t.code, "reason": t.reason, "query": t.query, "intervalDays": t.interval_days}
        for t in tasks
    ], ensure_ascii=False, indent=2))
    return 0


def _backup() -> int:
    settings = _settings()
    db = Database(settings.db_path)
    db.init()
    stamp = datetime.now(timezone.utc).strftime("%Y%m%d")
    dest = db.backup(settings.backups_dir / f"capex-{stamp}.db")
    print(str(dest))
    return 0


def _show_latest() -> int:
    settings = _settings()
    doc = Database(settings.db_path).latest_doc()
    if doc is None:
        print("no snapshot")
        return 1
    print(doc.model_dump_json(by_alias=True, indent=2))
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m app.cli")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("doctor")
    run_p = sub.add_parser("run")
    run_p.add_argument("--now", action="store_true")
    run_p.add_argument("--dry-run", action="store_true")
    run_p.add_argument("--force", action="store_true")
    sub.add_parser("backup")
    sub.add_parser("show-latest")
    sub.add_parser("plan")
    args = parser.parse_args(argv)
    if args.command == "doctor":
        return asyncio.run(_doctor())
    if args.command == "run":
        return asyncio.run(_run(args.force, args.dry_run))
    if args.command == "backup":
        return _backup()
    if args.command == "show-latest":
        return _show_latest()
    if args.command == "plan":
        return _plan()
    return 2


if __name__ == "__main__":
    sys.exit(main())
