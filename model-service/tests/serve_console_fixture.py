"""Temporary isolated console for manual UI checks. No real model credentials."""

import argparse
import tempfile
from pathlib import Path

import uvicorn

from xiaohang_console.app import create_console
from xiaohang_console.config_store import ConfigStore
from xiaohang_console.runtime import Runtime


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=18766)
    parser.add_argument("--api-port", type=int, default=18767)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="xiaohang-console-ui-") as directory:
        runtime = Runtime(Path(__file__).resolve().parents[1], args.api_port)
        runtime.store = ConfigStore(Path(directory))
        runtime.directory = Path(directory) / ".console"
        app = create_console(runtime, "isolated-ui-test", port=args.port)
        server = uvicorn.Server(
            uvicorn.Config(
                app, host="127.0.0.1", port=args.port, access_log=False, log_level="warning"
            )
        )
        app.state.shutdown = lambda: setattr(server, "should_exit", True)
        print(f"Isolated UI: http://127.0.0.1:{args.port}/#token=isolated-ui-test", flush=True)
        server.run()


if __name__ == "__main__":
    main()
