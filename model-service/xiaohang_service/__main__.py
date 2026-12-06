import argparse
import os
from pathlib import Path

import uvicorn

from .app import create_app
from .config import Settings


def main():
    parser = argparse.ArgumentParser(description="启动小航模型服务（默认模拟模式）")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8000)
    parser.add_argument("--ssl-certfile")
    parser.add_argument("--ssl-keyfile")
    args = parser.parse_args()
    settings = Settings()
    if (
        args.host not in {"127.0.0.1", "::1", "localhost"}
        and not settings.service_token.get_secret_value()
    ):
        parser.error("对外监听前请配置 XH_SERVICE_TOKEN；本机联调使用默认 127.0.0.1。")
    device_db = os.getenv("XH_DEVICE_DB", "")
    if device_db and not (args.ssl_certfile and args.ssl_keyfile):
        parser.error("手机配对服务必须启用 HTTPS。")
    app = create_app(
        settings,
        control_token=os.getenv("XH_CONSOLE_CONTROL_TOKEN", ""),
        device_db=Path(device_db) if device_db else None,
    )
    server = uvicorn.Server(
        uvicorn.Config(
            app,
            host=args.host,
            port=args.port,
            timeout_graceful_shutdown=20,
            ssl_certfile=args.ssl_certfile,
            ssl_keyfile=args.ssl_keyfile,
            proxy_headers=False,
        )
    )
    app.state.shutdown = lambda: setattr(server, "should_exit", True)
    server.run()


if __name__ == "__main__":
    main()
