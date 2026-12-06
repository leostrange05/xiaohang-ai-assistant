import argparse
import os

import uvicorn

from .app import create_app
from .config import Settings


def main():
    parser = argparse.ArgumentParser(description="启动小航模型服务（默认模拟模式）")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8000)
    args = parser.parse_args()
    settings = Settings()
    if (
        args.host not in {"127.0.0.1", "::1", "localhost"}
        and not settings.service_token.get_secret_value()
    ):
        parser.error("对外监听前请配置 XH_SERVICE_TOKEN；本机联调使用默认 127.0.0.1。")
    app = create_app(settings, control_token=os.getenv("XH_CONSOLE_CONTROL_TOKEN", ""))
    server = uvicorn.Server(
        uvicorn.Config(app, host=args.host, port=args.port, timeout_graceful_shutdown=20)
    )
    app.state.shutdown = lambda: setattr(server, "should_exit", True)
    server.run()


if __name__ == "__main__":
    main()
