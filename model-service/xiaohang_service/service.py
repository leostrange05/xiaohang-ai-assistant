import asyncio
import json

from pydantic import ValidationError

from .config import Settings
from .errors import ServiceError
from .prompts import debugging_messages, generation_messages
from .providers import Completion, Provider
from .schemas import (
    DebugFeedback,
    DebugRequest,
    DebugResponse,
    GenerateRequest,
    GenerateResponse,
    Role,
)


class ModelService:
    def __init__(self, settings: Settings, provider: Provider):
        self.settings = settings
        self.provider = provider
        self.attempts = 0
        self.in_flight = 0

    async def _complete(
        self, messages, max_tokens, temperature, *, json_output=False, provider=None
    ) -> Completion:
        # No await between checking and reserving: atomic within this worker's event loop.
        if self.attempts >= self.settings.max_requests:
            raise ServiceError("request_budget_exhausted", "本次服务进程的调用次数已达上限。", 429)
        if self.in_flight >= self.settings.max_concurrent_requests:
            raise ServiceError("service_busy", "模型服务正在处理其他请求，请稍后重试。", 503, True)
        self.attempts += 1
        self.in_flight += 1
        try:
            async with asyncio.timeout(self.settings.request_timeout_seconds):
                completion = await (provider or self.provider).complete(
                    messages,
                    min(max_tokens, self.settings.max_output_tokens),
                    temperature,
                    json_output=json_output,
                )
        except TimeoutError as exc:
            raise ServiceError("upstream_timeout", "模型调用超过总时间限制。", 504, True) from exc
        finally:
            self.in_flight -= 1

        if completion.finish_reason == "content_filter":
            raise ServiceError("model_refused", "模型未提供可用结果。")
        if completion.finish_reason != "stop":
            raise ServiceError(
                "incomplete_output", "模型输出被截断或未正常结束，请缩短任务后重试。", 502, True
            )
        if not completion.content.strip():
            raise ServiceError("empty_output", "模型返回了空内容。", 502, True)
        return completion

    async def generate(self, request: GenerateRequest, request_id: str) -> GenerateResponse:
        result = await self._complete(
            generation_messages(request), request.max_tokens, request.temperature
        )
        return GenerateResponse(
            request_id=request_id,
            role=request.role,
            source=result.source,
            model=result.model,
            content=result.content,
            usage=result.usage,
        )

    async def debug(self, request: DebugRequest, request_id: str) -> DebugResponse:
        result = await self._complete(
            debugging_messages(request), request.max_tokens, request.temperature, json_output=True
        )
        content = result.content.strip()
        # Tolerate a single enclosing code fence; never eval/execute the model output.
        lines = content.splitlines()
        if (
            len(lines) >= 3
            and lines[0].strip() in {"```json", "```"}
            and lines[-1].strip() == "```"
        ):
            content = "\n".join(lines[1:-1])
        try:
            feedback = DebugFeedback.model_validate(json.loads(content))
        except (ValueError, TypeError, ValidationError) as exc:
            raise ServiceError(
                "invalid_debug_output", "模型调试结果缺少字段或格式错误，请重试。", 502, True
            ) from exc
        return DebugResponse(
            request_id=request_id,
            role=Role.DEBUGGER,
            source=result.source,
            model=result.model,
            content=feedback.model_dump_json(),
            usage=result.usage,
            feedback=feedback,
        )
