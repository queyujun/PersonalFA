from __future__ import annotations

import argparse
import asyncio
import json
import sys
from datetime import datetime, timezone

import httpx

from app.config import Settings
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
        ("fred", "https://fred.stlouisfed.org/graph/fredgraph.csv?id=DGS10"),
        ("tencent", "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get?param=usCRWV.AM,day,,,5,qfq"),
        ("openrouter", "https://openrouter.ai/api/v1/models"),
    ]
    print(json.dumps({
        "data_dir": str(settings.data_dir),
        "database": str(settings.db_path),
        "app_token": "configured" if settings.has_app_token else "MISSING",
        "admin_token": "configured" if settings.has_admin_token else "MISSING",
        "tavily_key": "configured" if settings.tavily_api_key else "missing",
        "deepseek_key": "configured" if settings.deepseek_api_key else "missing",
    }, ensure_ascii=False, indent=2))
    ok = True
    async with httpx.AsyncClient(
        timeout=httpx.Timeout(12.0, connect=5.0),
        headers={"User-Agent": settings.source_user_agent},
        follow_redirects=True,
    ) as client:
        for name, url in checks:
            try:
                response = await client.get(url)
                status = "ok" if response.is_success else f"http_{response.status_code}"
                print(f"{name}: {status} bytes={len(response.content)}")
                ok = ok and response.is_success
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
        print(json.dumps({"skipped": result.skipped, "error": result.error}, ensure_ascii=False))
        return 0 if result.skipped else 1
    print(result.doc.model_dump_json(by_alias=True, indent=2))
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
    args = parser.parse_args(argv)
    if args.command == "doctor":
        return asyncio.run(_doctor())
    if args.command == "run":
        return asyncio.run(_run(args.force, args.dry_run))
    if args.command == "backup":
        return _backup()
    if args.command == "show-latest":
        return _show_latest()
    return 2


if __name__ == "__main__":
    sys.exit(main())
