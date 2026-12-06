"""Loopback TLS integration fixture. Only fixed test providers; no real model calls."""

import argparse
import json
import socket
import tempfile
from pathlib import Path

import qrcode
import uvicorn
from fastapi import Request
from test_access_bridge import FixtureProvider, settings

from xiaohang_console.tls import LocalIdentity
from xiaohang_service.app import create_app
from xiaohang_service.devices import DeviceStore
from xiaohang_service.errors import ServiceError


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--metadata", type=Path, required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="xh-pairing-fixture-") as directory:
        root = Path(directory)
        identity = LocalIdentity(root / "tls")
        identity.ensure()
        store = DeviceStore(root / "devices.db")
        app = create_app(
            settings(max_requests=200),
            FixtureProvider("deepseek-fixture"),
            FixtureProvider("qwen4b-fixture"),
            device_db=store.path,
        )
        sock = socket.socket()
        sock.bind(("127.0.0.1", 0))
        base = f"https://127.0.0.1:{sock.getsockname()[1]}"

        @app.post("/_fixture/issue")
        async def issue(request: Request):
            if request.headers.get("authorization") != "Bearer fixture-control":
                raise ServiceError("unauthorized", "fixture", 401)
            pending = store.issue("hybrid", 100)
            payload = json.dumps(
                {
                    "type": "xiaohang-pair",
                    "version": 1,
                    "base_url": base,
                    "certificate_sha256": identity.fingerprint(),
                    "code": pending["code"],
                    "expires_at": int(pending["expires_at"]),
                },
                separators=(",", ":"),
            )
            qr = qrcode.QRCode(border=4)
            qr.add_data(payload)
            qr.make(fit=True)
            return {"payload": payload, "matrix": qr.get_matrix()}

        @app.post("/_fixture/policy")
        async def change_policy(request: Request, body: dict):
            if request.headers.get("authorization") != "Bearer fixture-control":
                raise ServiceError("unauthorized", "fixture", 401)
            return {"devices": store.update(body["id"], {"profile": body["profile"]})}

        args.metadata.parent.mkdir(parents=True, exist_ok=True)
        args.metadata.write_text(
            json.dumps({"url": base, "pin": identity.fingerprint()}), encoding="utf-8"
        )
        print(f"Pairing fixture: {base}", flush=True)
        try:
            uvicorn.Server(
                uvicorn.Config(
                    app,
                    ssl_certfile=str(identity.cert),
                    ssl_keyfile=str(identity.key),
                    proxy_headers=False,
                    access_log=False,
                    log_level="warning",
                )
            ).run(sockets=[sock])
        finally:
            args.metadata.unlink(missing_ok=True)


if __name__ == "__main__":
    main()
