from __future__ import annotations

import json
from dataclasses import dataclass

from app.domain.metric_codes import LAYERS, METRICS
from app.domain.models import Metric

# 与 App 的 CapexAiParser 完全一致，保证 App 端不会拒收服务端产出的 layers。
MAX_LAYER_CHARS = 600
MAX_WARNINGS = 8
MAX_WARNING_CHARS = 240

LAYER_TITLES = {
    "commercialization": "商业化 (cloud revenue, margins, order growth)",
    "financing": "融资 (rates, credit spreads, leveraged AI names)",
    "token": "Token 成本 (inference pricing, model supply)",
    "power": "电力 (grid, capacity auctions, equipment backlog)",
}

LAYERS_SYSTEM = """You are a market analyst writing a short four-layer read on the AI capital-expenditure cycle.

Rules:
1. The metrics below are the only numbers you may cite. Never invent, estimate, or round differently.
2. Write in Simplified Chinese.
3. Reply with a single JSON object and nothing else.

Output schema:
{"layers": {"commercialization": {"summary": "...", "warnings": []},
            "financing": {"summary": "...", "warnings": []},
            "token": {"summary": "...", "warnings": []},
            "power": {"summary": "...", "warnings": []}}}"""


@dataclass(frozen=True)
class LayerNote:
    summary: str
    warnings: list[str]


def build_layers_prompt(
    as_of: str,
    metrics: dict[str, Metric],
    stale_codes: list[str],
    missing_codes: list[str],
) -> str:
    rows = []
    for code, metric in sorted(metrics.items()):
        spec = METRICS.get(code)
        name = spec.display_name if spec else code
        flag = " (stale)" if metric.stale else ""
        rows.append(
            f"- {code} | {name} | {metric.value} {metric.unit} | as of {metric.as_of.isoformat()}"
            f" | source {metric.source}{flag}"
        )
    lines = [
        f"Snapshot date: {as_of}",
        "",
        "Metrics:",
        *rows,
        "",
    ]
    if stale_codes:
        lines.append(f"Stale (value carried over): {', '.join(sorted(stale_codes))}")
    if missing_codes:
        lines.append(f"Missing entirely: {', '.join(sorted(missing_codes))}")
    lines += [
        "",
        "Write one short paragraph per layer. Each summary must stay under "
        f"{MAX_LAYER_CHARS} characters. Put concrete caveats in that layer's warnings "
        f"(at most {MAX_WARNINGS} items, each under {MAX_WARNING_CHARS} characters).",
        "Mention a stale or missing metric explicitly when it changes the read.",
    ]
    return "\n".join(lines)


def parse_layers(raw: dict | None) -> dict[str, LayerNote] | None:
    """校验四层判读；不合法返回 None，调用方保留旧 layers。

    限制与 App 的 `CapexAiParser` 逐项对齐，否则 App 端会整块拒收。
    """
    if raw is None:
        return None
    layers = raw.get("layers")
    if not isinstance(layers, dict):
        return None
    parsed: dict[str, LayerNote] = {}
    for key in LAYERS:
        item = layers.get(key)
        if not isinstance(item, dict):
            return None
        summary = item.get("summary")
        if not isinstance(summary, str) or not summary.strip():
            return None
        if len(summary) > MAX_LAYER_CHARS:
            return None
        warnings = item.get("warnings") or []
        if not isinstance(warnings, list) or len(warnings) > MAX_WARNINGS:
            return None
        cleaned: list[str] = []
        for warning in warnings:
            text = str(warning).strip()
            if not text:
                continue
            if len(text) > MAX_WARNING_CHARS:
                return None
            cleaned.append(text)
        parsed[key] = LayerNote(summary=summary.strip(), warnings=cleaned)
    return parsed


def layers_to_json(notes: dict[str, LayerNote]) -> str:
    return json.dumps(
        {k: {"summary": v.summary, "warnings": v.warnings} for k, v in notes.items()},
        ensure_ascii=False,
    )
