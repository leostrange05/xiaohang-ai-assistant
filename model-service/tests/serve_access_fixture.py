"""Loopback-only HTTP fixture for Android contract tests. Never contacts a model."""

import os
import socket

import uvicorn
from test_access_bridge import FixtureProvider, settings

from xiaohang_service.app import create_app

if __name__ == "__main__":
    sock = socket.socket()
    sock.bind(("127.0.0.1", 0))
    app = create_app(
        settings(), FixtureProvider("deepseek-fixture"), FixtureProvider("qwen4b-fixture")
    )
    print(f"Fixture PID={os.getpid()} URL=http://127.0.0.1:{sock.getsockname()[1]}", flush=True)
    uvicorn.Server(uvicorn.Config(app, log_level="warning", access_log=False)).run(sockets=[sock])
