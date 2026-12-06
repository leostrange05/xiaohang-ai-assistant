import argparse
import json
import os
import secrets
import socket
import tempfile
from pathlib import Path

import uvicorn

from .app import create_console
from .runtime import Runtime


def main():
    parser = argparse.ArgumentParser(description="启动小航本机服务控制台")
    parser.add_argument("--port", type=int, default=18765)
    parser.add_argument("--api-port", type=int, default=8765)
    args = parser.parse_args()
    if (
        not all(1024 <= p <= 65535 for p in (args.port, args.api_port))
        or args.port == args.api_port
    ):
        parser.error("控制台和 API 端口应为不同的 1024–65535 端口。")
    root = Path(__file__).resolve().parents[1]
    runtime = Runtime(root, args.api_port)
    runtime.directory.mkdir(exist_ok=True)
    sock = socket.socket()
    try:
        sock.bind(("127.0.0.1", args.port))
    except OSError:
        parser.error("控制台端口被占用；请使用启动脚本打开已有控制台。")
    token, instance = secrets.token_urlsafe(32), secrets.token_hex(12)
    state = {
        "pid": os.getpid(),
        "instance": instance,
        "url": f"http://127.0.0.1:{args.port}",
        "token": token,
        "api_port": args.api_port,
    }
    target = runtime.directory / "console.json"
    fd, temporary = tempfile.mkstemp(dir=runtime.directory, suffix=".tmp")
    with os.fdopen(fd, "w", encoding="utf-8") as out:
        json.dump(state, out)
    os.replace(temporary, target)
    app = create_console(runtime, token, port=args.port, instance=instance)
    server = uvicorn.Server(uvicorn.Config(app, access_log=False, log_level="warning"))
    app.state.shutdown = lambda: setattr(server, "should_exit", True)
    try:
        server.run(sockets=[sock])
    finally:
        sock.close()
        try:
            if json.loads(target.read_text(encoding="utf-8"))["instance"] == instance:
                target.unlink()
        except (OSError, ValueError, KeyError):
            pass


if __name__ == "__main__":
    main()
