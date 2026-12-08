from __future__ import annotations

import asyncio
import logging
from datetime import datetime, timedelta, timezone
from zoneinfo import ZoneInfo

from apscheduler.schedulers.blocking import BlockingScheduler
from apscheduler.triggers.cron import CronTrigger

from app.config import Settings
from app.pipeline.run import Pipeline
from app.scheduler.lock import exclusive_lock
from app.store.db import Database

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
log = logging.getLogger("capex.scheduler")


def run_daily(settings: Settings | None = None) -> None:
    settings = settings or Settings()
    settings.prepare_dirs()
    db = Database(settings.db_path)
    db.init()
    with exclusive_lock(settings.data_dir / "run.lock") as acquired:
        if not acquired:
            log.warning("another capex run holds the lock; skipping")
            return
        try:
            result = asyncio.run(Pipeline(settings, db).run(force=False))
            log.info("run result skipped=%s stored=%s error=%s", result.skipped, result.stored, result.error)
        except Exception:  # noqa: BLE001
            log.exception("capex daily run failed")


def catch_up_if_stale(settings: Settings) -> None:
    db = Database(settings.db_path)
    latest = db.latest()
    if latest is None:
        run_daily(settings)
        return
    generated = datetime.fromisoformat(latest["generated_at"])
    if generated.tzinfo is None:
        generated = generated.replace(tzinfo=timezone.utc)
    if datetime.now(timezone.utc) - generated > timedelta(hours=36):
        log.info("latest snapshot older than 36h; running catch-up")
        run_daily(settings)


def main() -> None:
    settings = Settings()
    settings.prepare_dirs()
    Database(settings.db_path).init()
    catch_up_if_stale(settings)
    tz = ZoneInfo(settings.timezone)
    scheduler = BlockingScheduler(timezone=tz)
    scheduler.add_job(
        run_daily,
        CronTrigger(hour=settings.daily_hour, minute=settings.daily_minute, timezone=tz),
        id="daily",
        coalesce=True,
        max_instances=1,
        misfire_grace_time=3600,
        kwargs={"settings": settings},
    )
    log.info("scheduler started at %02d:%02d %s", settings.daily_hour, settings.daily_minute, settings.timezone)
    scheduler.start()


if __name__ == "__main__":
    main()
