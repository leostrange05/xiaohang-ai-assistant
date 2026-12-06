from pathlib import Path
from typing import Literal

import httpx
from pydantic import Field, SecretStr, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_prefix="XH_",
        env_file=Path(__file__).resolve().parents[1] / ".env",
        env_file_encoding="utf-8",
        extra="ignore",
        hide_input_in_errors=True,
    )

    provider: Literal["mock", "openai_compatible"] = "mock"
    api_base_url: str = ""
    model_name: str = ""
    api_key: SecretStr = SecretStr("")
    service_token: SecretStr = SecretStr("")
    request_timeout_seconds: float = Field(default=60, gt=0, le=300)
    max_output_tokens: int = Field(default=1024, ge=64, le=8192)
    max_requests: int = Field(default=100, ge=1)
    max_concurrent_requests: int = Field(default=2, ge=1, le=32)
    trust_env: bool = False
    json_mode: bool = False
    # Provider extension: omit it unless the selected upstream explicitly supports it.
    thinking_mode: Literal["omit", "disabled", "enabled"] = "omit"
    review_api_base_url: str = ""
    review_model_name: str = ""
    review_api_key: SecretStr = SecretStr("")
    review_json_mode: bool = False
    runner_enabled: bool = False
    # Optional Windows CLI workaround; the distro must use Docker Desktop integration.
    docker_wsl_distribution: str = Field(
        default="", pattern=r"^(?:[A-Za-z0-9][A-Za-z0-9_.-]{0,99})?$"
    )

    @model_validator(mode="after")
    def validate_upstream(self):
        if self.provider == "openai_compatible":
            if not self.model_name.strip():
                raise ValueError("真实模型模式需要配置 XH_MODEL_NAME")
            url = httpx.URL(self.api_base_url)
            if url.scheme not in {"http", "https"} or not url.host:
                raise ValueError("XH_API_BASE_URL 必须是有效的 HTTP(S) 基础地址")
            if url.userinfo or url.query or url.fragment:
                raise ValueError("API 基础地址不得包含凭据、查询参数或片段")
            if url.path.rstrip("/").endswith("/chat/completions"):
                raise ValueError("XH_API_BASE_URL 应为基础地址，不包含 /chat/completions")
        if bool(self.review_api_base_url.strip()) != bool(self.review_model_name.strip()):
            raise ValueError("4B 审查模型的基础地址与模型名必须同时填写或同时留空")
        if self.review_api_base_url:
            review = httpx.URL(self.review_api_base_url)
            if review.scheme not in {"http", "https"} or not review.host:
                raise ValueError("4B 审查模型基础地址无效")
            if review.userinfo or review.query or review.fragment:
                raise ValueError("4B 审查模型地址不能包含凭据、参数或片段")
            if review.scheme == "http" and review.host not in {"127.0.0.1", "localhost", "::1"}:
                raise ValueError("4B 模型的明文 HTTP 地址仅限电脑本机")
            if review.path.rstrip("/").endswith("/chat/completions"):
                raise ValueError("4B 审查模型应填写基础地址，不包含 /chat/completions")
        return self
