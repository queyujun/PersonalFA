from __future__ import annotations

import hashlib
from datetime import date, datetime, timezone

import pytest
from fastapi.testclient import TestClient

from app.api.auth import token_digest
from app.config import Settings
from app.domain.models import Metric, Provenance, SnapshotDoc
from app.main import create_app
from app.store.db import Database

APP_TOKEN = "test-app-token"


@pytest.fixture()
def client(tmp_path):
    settings = Settings(
        data_dir=tmp_path,
        database_path=str(tmp_path / "capex.db"),
        app_token_sha256=token_digest(APP_TOKEN),
        admin_token_sha256=hashlib.sha256(b"admin").hexdigest(),
    )
    db = Database(settings.db_path)
    db.init()
    doc = SnapshotDoc(
        snapshot_id="snap_20261208_01",
        as_of=date(2026, 12, 5),
        generated_at=datetime(2026, 12, 8, 7, 2, tzinfo=timezone.utc),
        status="partial",
        metrics={
            "dgs10": Metric(
                value=5.07,
                unit="%",
                as_of=date(2026, 12, 5),
                source="FRED DGS10",
                method="auto",
                provenance=Provenance(
                    kind="official",
                    url="https://fred.stlouisfed.org/series/DGS10",
                    retrieved_at=datetime.now(timezone.utc),
                ),
            )
        },
    )
    db.insert_snapshot(doc)
    return TestClient(create_app(settings, db))


def _headers() -> dict[str, str]:
    return {"Authorization": f"Bearer {APP_TOKEN}"}


def test_latest_requires_bearer_and_supports_304(client) -> None:
    assert client.get("/api/capex/v1/snapshots/latest").status_code == 401
    first = client.get("/api/capex/v1/snapshots/latest", headers=_headers())
    assert first.status_code == 200
    assert first.json()["schemaVersion"] == 1
    assert first.json()["metrics"]["dgs10"]["value"] == 5.07
    assert first.headers["X-Snapshot-As-Of"] == "2026-12-05"
    etag = first.headers["ETag"]
    second = client.get(
        "/api/capex/v1/snapshots/latest",
        headers={**_headers(), "If-None-Match": etag},
    )
    assert second.status_code == 304


def test_wrong_token_and_query_token_are_rejected(client) -> None:
    assert client.get("/api/capex/v1/snapshots/latest", headers={"Authorization": "Bearer wrong"}).status_code == 401
    assert client.get(f"/api/capex/v1/snapshots/latest?token={APP_TOKEN}").status_code == 401


def test_health_and_history(client) -> None:
    assert client.get("/healthz").json() == {"status": "ok"}
    history = client.get("/api/capex/v1/snapshots", headers=_headers())
    assert history.status_code == 200
    assert history.json()[0]["snapshotId"] == "snap_20261208_01"
