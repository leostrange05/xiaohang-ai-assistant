import logging
import secrets
from contextlib import asynccontextmanager
from typing import Annotated
from uuid import uuid4

import httpx
from fastapi import Depends, FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from starlette.concurrency import run_in_threadpool

from .agent_access import (
    AgentRequest,
    AgentResponse,
    ExecuteRequest,
    agent_result,
    capabilities,
    course_service,
)
from .config import Settings
from .errors import ServiceError
from .providers import MockProvider, OpenAICompatibleProvider, Provider
from .schemas import DebugRequest, DebugResponse, ErrorResponse, GenerateRequest, GenerateResponse
from .service import ModelService

logger = logging.getLogger(__name__)


def create_app(
    settings: Settings | None = None,
    provider: Provider | None = None,
    review_provider: Provider | None = None,
) -> FastAPI:
    config = settings or Settings()

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        async with httpx.AsyncClient(
            timeout=config.request_timeout_seconds,
            trust_env=config.trust_env,
            follow_redirects=False,
        ) as client:
            selected = provider
            if selected is None:
                selected = (
                    MockProvider()
                    if config.provider == "mock"
                    else OpenAICompatibleProvider(config, client)
                )
            app.state.service = ModelService(config, selected)
            app.state.review_provider = review_provider
            if review_provider is None and config.review_api_base_url and config.review_model_name:
                review_settings = config.model_copy(
                    update={
                        "api_base_url": config.review_api_base_url,
                        "model_name": config.review_model_name,
                        "api_key": config.review_api_key,
                        "json_mode": config.review_json_mode,
                        "thinking_mode": "omit",
                    }
                )
                app.state.review_provider = OpenAICompatibleProvider(review_settings, client)
            yield

    app = FastAPI(
        title="小航模型服务",
        version="0.2.0",
        description="C 的模型接入与调试服务。协作接口需要真实模型配置；四阶段调度沿用 B 的实现。",
        lifespan=lifespan,
    )
    bearer = HTTPBearer(auto_error=False)

    async def authorize(
        credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(bearer)],
    ):
        expected = config.service_token.get_secret_value()
        if expected and (
            credentials is None
            or not secrets.compare_digest(credentials.credentials.encode(), expected.encode())
        ):
            raise ServiceError("unauthorized", "缺少或错误的服务访问令牌。", 401)

    @app.middleware("http")
    async def identify_request(request: Request, call_next):
        request.state.request_id = uuid4().hex
        try:
            response = await call_next(request)
        except Exception:
            # Do not log model prompts, API keys, exception bodies, or user code.
            logger.error("Unhandled request failure id=%s", request.state.request_id)
            response = error_response(
                request, ServiceError("internal_error", "服务内部错误，请联系 C。", 500)
            )
        response.headers["X-Request-ID"] = request.state.request_id
        return response

    def error_response(request: Request, error: ServiceError):
        payload = ErrorResponse(
            request_id=request.state.request_id,
            error={"code": error.code, "message": error.message, "retryable": error.retryable},
        )
        headers = {"WWW-Authenticate": "Bearer"} if error.status == 401 else None
        return JSONResponse(status_code=error.status, content=payload.model_dump(), headers=headers)

    @app.exception_handler(ServiceError)
    async def handle_service_error(request: Request, error: ServiceError):
        return error_response(request, error)

    @app.exception_handler(RequestValidationError)
    async def handle_invalid_request(request: Request, error: RequestValidationError):
        return error_response(
            request,
            ServiceError("invalid_request", "请求参数无效，请对照 /docs 检查字段和长度。", 422),
        )

    @app.get("/health")
    async def health():
        return {
            "status": "ok",
            "provider": config.provider,
            "model": "mock-v1" if config.provider == "mock" else config.model_name,
            "auth_required": bool(config.service_token.get_secret_value()),
        }

    error_docs = {
        status: {"model": ErrorResponse} for status in (401, 422, 429, 500, 502, 503, 504)
    }

    @app.post(
        "/v1/generate",
        response_model=GenerateResponse,
        responses=error_docs,
        dependencies=[Depends(authorize)],
    )
    async def generate(body: GenerateRequest, request: Request):
        return await request.app.state.service.generate(body, request.state.request_id)

    @app.post(
        "/v1/debug",
        response_model=DebugResponse,
        responses=error_docs,
        dependencies=[Depends(authorize)],
    )
    async def debug(body: DebugRequest, request: Request):
        return await request.app.state.service.debug(body, request.state.request_id)

    @app.get("/v1/capabilities", dependencies=[Depends(authorize)])
    async def access_capabilities():
        return capabilities(config)

    @app.post("/v1/agent", response_model=AgentResponse, dependencies=[Depends(authorize)])
    async def agent(body: AgentRequest, request: Request):
        return await agent_result(
            body,
            request.state.request_id,
            config,
            request.app.state.service,
            request.app.state.review_provider,
        )

    @app.post("/v1/execute", dependencies=[Depends(authorize)])
    async def execute(body: ExecuteRequest):
        if not config.service_token.get_secret_value():
            raise ServiceError("runner_token_required", "运行代码需要配置独立服务令牌。", 503)
        if not config.runner_enabled:
            raise ServiceError("runner_disabled", "电脑隔离执行尚未启用；模型调用不受影响。", 503)
        try:
            return await run_in_threadpool(course_service.run_code, body.model_dump())
        except course_service.ExecutionError as exc:
            raise ServiceError("execution_failed", str(exc), exc.status) from exc

    return app
