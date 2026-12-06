import os
import secrets
import tempfile
from pathlib import Path

import httpx
from dotenv import dotenv_values, set_key
from pydantic import SecretStr, ValidationError

from xiaohang_service.config import Settings


class ConsoleError(Exception):
    def __init__(self, message, status=400):
        self.message = message
        self.status = status
        super().__init__(message)


SECRET_FIELDS = {"api_key", "review_api_key", "service_token"}


class ConfigStore:
    def __init__(self, root: Path):
        self.root = root
        self.path = root / ".env"

    def load(self):
        # Console-owned service uses this file, never stale shell XH_* overrides.
        fields = {name: field.default for name, field in Settings.model_fields.items()}
        if not self.path.exists():
            fields.update(
                api_base_url="https://api.deepseek.com",
                max_output_tokens=2048,
                thinking_mode="disabled",
                json_mode=True,
            )
        values = dotenv_values(self.path, interpolate=False) if self.path.exists() else {}
        for name in fields:
            value = values.get("XH_" + name.upper())
            if value is not None:
                fields[name] = value
        try:
            return Settings(_env_file=None, **fields)
        except (ValidationError, ValueError, httpx.InvalidURL) as exc:
            raise ConsoleError(
                ".env 配置无效，请检查模型地址、型号和数值范围；未显示敏感原文。"
            ) from exc

    def public(self):
        config = self.load()
        result = config.model_dump(exclude=SECRET_FIELDS)
        for name in SECRET_FIELDS:
            result[name + "_set"] = bool(getattr(config, name).get_secret_value())
        return result

    def save(self, values):
        allowed = set(Settings.model_fields) - {"provider"}
        clears = {"clear_api_key", "clear_review_api_key", "renew_service_token"}
        if not isinstance(values, dict) or set(values) - allowed - clears:
            raise ConsoleError("配置字段无效。")
        current = self.load()
        data = current.model_dump()
        for name, value in values.items():
            if name in clears:
                if not isinstance(value, bool):
                    raise ConsoleError("清除选项必须为布尔值。")
                continue
            if name in SECRET_FIELDS:
                if (
                    not isinstance(value, str)
                    or len(value) > 2048
                    or any(c in value for c in "\r\n")
                ):
                    raise ConsoleError("密钥或令牌格式无效。")
                if value.strip():
                    data[name] = SecretStr(value.strip())
            else:
                data[name] = value.strip() if isinstance(value, str) else value
        for name in ("api_key", "review_api_key"):
            if values.get("clear_" + name):
                data[name] = SecretStr("")
        if values.get("renew_service_token") or not data["service_token"].get_secret_value():
            data["service_token"] = SecretStr(secrets.token_urlsafe(24))
        # A partial setup is saved as unavailable, not presented as a working model.
        data["provider"] = "openai_compatible" if data["model_name"] else "mock"
        try:
            config = Settings(_env_file=None, **data)
        except (ValidationError, ValueError, httpx.InvalidURL) as exc:
            raise ConsoleError(
                "配置无效：请核对地址格式、输出/超时范围，微调模型地址与型号需同时填写。"
            ) from exc
        from httpx import URL, InvalidURL

        try:
            url = URL(config.api_base_url)
        except InvalidURL as exc:
            raise ConsoleError("DeepSeek 基础地址格式无效。") from exc
        if (
            url.scheme != "https"
            or url.host != "api.deepseek.com"
            or url.userinfo
            or url.query
            or url.fragment
            or url.path.rstrip("/").endswith(("/models", "/chat/completions"))
        ):
            raise ConsoleError("电脑协作模式使用 DeepSeek 官方 HTTPS 基础地址。")
        if config.review_api_base_url and URL(config.review_api_base_url).path.rstrip("/").endswith(
            ("/models", "/chat/completions")
        ):
            raise ConsoleError("微调模型请填写基础地址，不包含具体接口路径。")
        self.root.mkdir(parents=True, exist_ok=True)
        fd, temp = tempfile.mkstemp(prefix=".env-write-", dir=self.root)
        os.close(fd)
        try:
            Path(temp).write_text(
                self.path.read_text(encoding="utf-8")
                if self.path.exists()
                else "# Local operator settings. Never commit this file.\n",
                encoding="utf-8",
            )
            for name, value in config.model_dump().items():
                if isinstance(value, SecretStr):
                    value = value.get_secret_value()
                if isinstance(value, bool):
                    value = str(value).lower()
                set_key(temp, "XH_" + name.upper(), str(value), quote_mode="always")
            os.replace(temp, self.path)
        finally:
            if Path(temp).exists():
                Path(temp).unlink()
        return self.public()

    def environment(self):
        result = {k: v for k, v in os.environ.items() if not k.startswith("XH_")}
        config = self.load()
        for name, value in config.model_dump().items():
            if isinstance(value, SecretStr):
                value = value.get_secret_value()
            result["XH_" + name.upper()] = (
                str(value).lower() if isinstance(value, bool) else str(value)
            )
        return result

    def redact(self, text):
        text = str(text)
        try:
            config = self.load()
            for name in SECRET_FIELDS:
                value = getattr(config, name).get_secret_value()
                if value:
                    text = text.replace(value, "[hidden]")
        except ConsoleError:
            return "配置无效；请检查本机 .env。"
        return text
