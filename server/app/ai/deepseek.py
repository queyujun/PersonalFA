from __future__ import annotations

import json
from dataclasses import dataclass

import httpx

from app.config import Settings

DEEPSEEK_URL = "https://api.deepseek.com/chat/completions"
DEFAULT_MODEL = "deepseek-chat"


@dataclass(frozen=True)
class AiReply:
    text: str
    model: str
    prompt_tokens: int = 0
    completion_tokens: int = 0
    error: str | None = None

    @property
    def ok(self) -> bool:
        return self.error is None and bool(self.text)


class DeepSeekClient:
    """DeepSeek 的 OpenAI 兼容 chat/completions 封装。

    约束：
    - key 只进 `Authorization` 头，绝不进请求体、日志或快照；
    - `temperature=0` + `response_format=json_object` 让输出可解析；
    - 返回值里带 token 用量，供配额表记账。
    """

    def __init__(self, settings: Settings):
        self.settings = settings

    async def complete_json(
        self,
        client: httpx.AsyncClient,
        system: str,
        user: str,
        *,
        max_tokens: int = 1200,
        model: str = DEFAULT_MODEL,
    ) -> AiReply:
        if not self.settings.deepseek_api_key:
            return AiReply(text="", model=model, error="no_key")
        payload = {
            "model": model,
            "messages": [
                {"role": "system", "content": system},
                {"role": "user", "content": user},
            ],
            "temperature": 0.0,
            "max_tokens": max_tokens,
            "response_format": {"type": "json_object"},
            "stream": False,
        }
        try:
            response = await client.post(
                DEEPSEEK_URL,
                json=payload,
                headers={
                    "Authorization": f"Bearer {self.settings.deepseek_api_key}",
                    "Content-Type": "application/json",
                },
                timeout=httpx.Timeout(90.0, connect=10.0),
            )
            response.raise_for_status()
            body = response.json()
        except httpx.HTTPError as exc:
            return AiReply(text="", model=model, error=type(exc).__name__)
        except ValueError:
            return AiReply(text="", model=model, error="bad_json")

        try:
            choice = body["choices"][0]
            text = choice["message"]["content"] or ""
        except (KeyError, IndexError, TypeError):
            return AiReply(text="", model=model, error="bad_payload")

        usage = body.get("usage") or {}
        return AiReply(
            text=text,
            model=str(body.get("model") or model),
            prompt_tokens=int(usage.get("prompt_tokens") or 0),
            completion_tokens=int(usage.get("completion_tokens") or 0),
        )


def extract_json_object(text: str) -> str | None:
    """剥离 Markdown 围栏与前后解释文字，只保留第一个 `{` 到最后一个 `}`。

    与 App 的 `CapexAiParser.extractJsonObject` 同一策略，保证两端对模型输出的容忍度一致。
    """
    if not text:
        return None
    start = text.find("{")
    end = text.rfind("}")
    if start < 0 or end <= start:
        return None
    return text[start : end + 1]


def parse_json(text: str) -> dict | None:
    cleaned = extract_json_object(text)
    if cleaned is None:
        return None
    try:
        data = json.loads(cleaned)
    except ValueError:
        return None
    return data if isinstance(data, dict) else None
