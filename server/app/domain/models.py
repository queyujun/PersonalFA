from __future__ import annotations

from datetime import date, datetime
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator
from pydantic.alias_generators import to_camel

from app.domain.metric_codes import LAYERS, METRICS, UNIT_GW


class CamelModel(BaseModel):
    model_config = ConfigDict(
        alias_generator=to_camel,
        populate_by_name=True,
        extra="ignore",
    )


class Provenance(CamelModel):
    kind: Literal["official", "search"]
    url: str
    title: str | None = None
    quote: str | None = None
    retrieved_at: datetime


class Metric(CamelModel):
    value: float
    unit: str
    as_of: date
    source: str
    method: Literal["auto", "search", "remote"]
    confidence: float | None = None
    stale: bool = False
    note: str | None = None
    provenance: Provenance | None = None

    @field_validator("method")
    @classmethod
    def no_manual(cls, value: str) -> str:
        # The app treats "manual" as local-only and never overwritten by a remote.
        if value == "manual":
            raise ValueError("server must not emit method=manual")
        return value

    @field_validator("value")
    @classmethod
    def finite_value(cls, value: float) -> float:
        if value != value or value in (float("inf"), float("-inf")):
            raise ValueError("non-finite metric value")
        return value


class LayerNote(CamelModel):
    summary: str
    warnings: list[str] = Field(default_factory=list)


class AiInfo(CamelModel):
    model: str
    updated_at: datetime
    prompt_version: str = "layers-v1"


class SourceStatus(CamelModel):
    id: str
    ok: bool
    metrics: int = 0
    latency_ms: int | None = None
    error: str | None = None


class SnapshotDoc(CamelModel):
    schema_version: int = 1
    snapshot_id: str
    as_of: date
    generated_at: datetime
    status: Literal["ok", "partial", "failed"]
    ai: AiInfo | None = None
    metrics: dict[str, Metric] = Field(default_factory=dict)
    layers: dict[str, LayerNote] = Field(default_factory=dict)
    warnings: list[str] = Field(default_factory=list)
    sources: list[SourceStatus] = Field(default_factory=list)

    @field_validator("layers")
    @classmethod
    def known_layers(cls, value: dict[str, LayerNote]) -> dict[str, LayerNote]:
        unknown = set(value) - set(LAYERS)
        if unknown:
            raise ValueError(f"unknown layer keys: {sorted(unknown)}")
        return value

    def validate_contract(self) -> None:
        for code, metric in self.metrics.items():
            spec = METRICS.get(code)
            if spec is None:
                raise ValueError(f"unknown metric code: {code}")
            if metric.unit != spec.unit:
                raise ValueError(f"unit mismatch for {code}: {metric.unit!r} != {spec.unit!r}")
            if not (spec.min_value <= metric.value <= spec.max_value):
                raise ValueError(f"value out of range for {code}: {metric.value}")
            if not metric.provenance or not metric.provenance.url.startswith("https://"):
                raise ValueError(f"metric {code} lacks an https provenance URL")
        if self.metrics.get("eia_monthly_additions") and self.metrics["eia_monthly_additions"].unit != UNIT_GW:
            raise ValueError("eia unit must be GW")
