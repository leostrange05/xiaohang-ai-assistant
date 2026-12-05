import json
from dataclasses import dataclass
from typing import Literal, Protocol

import httpx
from pydantic import ValidationError

from .config import Settings
from .errors import ServiceError
from .schemas import TokenUsage


@dataclass
class Completion:
    content: str
    model: str
    source: Literal["mock", "model"]
    finish_reason: str | None = "stop"
    usage: TokenUsage | None = None


class Provider(Protocol):
    async def complete(
        self,
        messages: list[dict[str, str]],
        max_tokens: int,
        temperature: float,
        *,
        json_output: bool = False,
    ) -> Completion: ...


class MockProvider:
    async def complete(self, messages, max_tokens, temperature, *, json_output=False):
        if json_output:
            content = json.dumps(
                {
                    "diagnosis": "[模拟] 这是固定联调数据，尚未调用模型诊断代码。",
                    "evidence": ["[模拟] 本模式只验证请求和响应链路，不判断代码错误。"],
                    "suggestions": ["[模拟] 配置真实 API 后重新验证调试能力。"],
                    "verification_steps": ["[模拟] 用已知错误及测试用例核对真实模型结果。"],
                    "suggested_code": None,
                },
                ensure_ascii=False,
            )
        else:
            role = json.loads(messages[-1]["content"])["role"]
            content = f"[模拟] 已接收 {role} 阶段请求。这是固定联调响应，未调用真实模型。"
        return Completion(content=content, model="mock-v1", source="mock")


class OpenAICompatibleProvider:
    """A single non-streaming Chat Completions request; no automatic paid retries."""

    def __init__(self, settings: Settings, client: httpx.AsyncClient):
        self.settings = settings
        self.client = client

    async def complete(self, messages, max_tokens, temperature, *, json_output=False):
        headers = {"Content-Type": "application/json"}
        if self.settings.api_key.get_secret_value():
            headers["Authorization"] = f"Bearer {self.settings.api_key.get_secret_value()}"
        body = {
            "model": self.settings.model_name,
            "messages": messages,
            "max_tokens": max_tokens,
            "temperature": temperature,
            "stream": False,
        }
        if json_output and self.settings.json_mode:
            body["response_format"] = {"type": "json_object"}
        if self.settings.thinking_mode != "omit":
            body["thinking"] = {"type": self.settings.thinking_mode}
        try:
            response = await self.client.post(
                self.settings.api_base_url.rstrip("/") + "/chat/completions",
                headers=headers,
                json=body,
            )
        except httpx.TimeoutException as exc:
            raise ServiceError("upstream_timeout", "模型服务响应超时。", 504, True) from exc
        except httpx.RequestError as exc:
            raise ServiceError(
                "upstream_unreachable", "无法连接模型服务，请检查服务端网络配置。", 502, True
            ) from exc

        if response.status_code in {401, 403}:
            raise ServiceError("upstream_auth_failed", "模型服务鉴权失败，请由 C 检查配置。")
        if response.status_code == 402:
            raise ServiceError("upstream_quota_exhausted", "模型账户余额或额度不足，请由 C 检查。")
        if response.status_code == 429:
            raise ServiceError("upstream_rate_limited", "模型服务暂时限流，请稍后重试。", 503, True)
        if response.status_code == 408:
            raise ServiceError("upstream_timeout", "模型服务响应超时。", 504, True)
        if response.status_code >= 500:
            raise ServiceError("upstream_unavailable", "模型服务暂不可用。", 502, True)
        if not 200 <= response.status_code < 300:
            raise ServiceError(
                "upstream_request_rejected", "模型服务拒绝请求，请检查模型名和协议兼容性。"
            )

        # Never return the upstream error body, headers, or connection URL to a client.
        try:
            data = response.json()
            choice = data["choices"][0]
            content = choice["message"].get("content")
            finish_reason = choice.get("finish_reason")
            if content is None:
                content = ""
            if not isinstance(content, str):
                raise ValueError("Unsupported content type")
            if finish_reason is not None and not isinstance(finish_reason, str):
                raise ValueError("Unsupported finish reason")
            usage = TokenUsage.model_validate(data["usage"]) if data.get("usage") else None
        except (
            ValueError,
            TypeError,
            KeyError,
            IndexError,
            AttributeError,
            ValidationError,
        ) as exc:
            raise ServiceError(
                "invalid_upstream_response", "模型服务返回了无法解析的响应。", 502, True
            ) from exc
        reported_model = data.get("model")
        return Completion(
            content=content,
            model=(
                reported_model
                if isinstance(reported_model, str) and reported_model.strip()
                else self.settings.model_name
            ),
            source="model",
            finish_reason=finish_reason,
            usage=usage,
        )
