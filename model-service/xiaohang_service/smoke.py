"""Exercise the running HTTP service independently of the Android application."""

import argparse
import json
from pathlib import Path

import httpx

from .config import Settings


def main():
    parser = argparse.ArgumentParser(description="验证服务健康、单阶段调用和调试接口")
    parser.add_argument("--url", default="http://127.0.0.1:8000")
    parser.add_argument("--allow-real", action="store_true", help="允许两次真实模型调用")
    args = parser.parse_args()
    settings = Settings()
    headers = {}
    if token := settings.service_token.get_secret_value():
        headers["Authorization"] = f"Bearer {token}"
    examples = Path(__file__).resolve().parents[1] / "examples"
    with httpx.Client(
        base_url=args.url,
        headers=headers,
        timeout=settings.request_timeout_seconds + 10,
        trust_env=False,
    ) as client:
        health = client.get("/health")
        health.raise_for_status()
        print("health:", json.dumps(health.json(), ensure_ascii=False))
        if health.json()["provider"] != "mock" and not args.allow_real:
            parser.error("当前服务使用真实模型；如要发送两次模型请求，请添加 --allow-real。")
        for endpoint, filename in [
            ("/v1/generate", "generate-request.json"),
            ("/v1/debug", "debug-request.json"),
        ]:
            payload = json.loads((examples / filename).read_text(encoding="utf-8"))
            response = client.post(endpoint, json=payload)
            print(endpoint, response.status_code)
            print(json.dumps(response.json(), ensure_ascii=False, indent=2))
            response.raise_for_status()
            if not response.json().get("success"):
                raise SystemExit("接口未返回成功结果")


if __name__ == "__main__":
    main()
