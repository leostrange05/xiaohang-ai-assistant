"""Own the two loopback processes used by an installed reviewer handoff."""

import asyncio
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
from time import monotonic

import httpx

from .config_store import ConsoleError


MODEL = "qwen3-4b-code-review-final"
BASE_URL = "http://127.0.0.1:18083/v1"
FLAGS = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0


class LocalReviewer:
    def __init__(self, directory: Path):
        self.directory = directory
        self.model = None
        self.bridge = None
        self.ready = False

    def state(self):
        model_alive = self.model is not None and self.model.poll() is None
        bridge_alive = self.bridge is not None and self.bridge.poll() is None
        return {
            "installed": (self.directory / "local-review.json").is_file(),
            "running": model_alive or bridge_alive,
            "ready": self.ready and model_alive and bridge_alive,
        }

    def installation(self):
        try:
            data = json.loads((self.directory / "local-review.json").read_text(encoding="utf-8-sig"))
            package = Path(data["package_dir"]).resolve(strict=True)
            base = Path(data["base_path"]).resolve(strict=True)
            server = Path(data["server_exe"]).resolve(strict=True)
            device = data.get("device", "")
            if not isinstance(device, str):
                raise ValueError("device")
            for metadata in ("gguf-base.json", "conversion.json"):
                record = json.loads((package / "deploy" / metadata).read_text(encoding="utf-8"))
                path = base if metadata == "gguf-base.json" else package / "deploy" / record["file"]
                if metadata == "conversion.json" and path.resolve().parent != package / "deploy":
                    raise ValueError("adapter path")
                with path.open("rb") as stream:
                    valid = path.stat().st_size == record["bytes"] and hashlib.file_digest(stream, "sha256").hexdigest() == record["sha256"]
                if not valid:
                    raise ValueError("checksum")
            if not (package / "adapter/chat_template.jinja").is_file() or not (package / "deploy/reviewer_bridge.py").is_file():
                raise ValueError("handoff incomplete")
            return package, base, server, device
        except (OSError, ValueError, KeyError, TypeError) as exc:
            raise ConsoleError("本机微调模型 安装配置、交接包或模型校验失败，请检查 .console/local-review.json 和模型文件。", 503) from exc

    async def free_port(self, port):
        try:
            _, writer = await asyncio.wait_for(asyncio.open_connection("127.0.0.1", port), 1)
        except (OSError, TimeoutError):
            return
        writer.close()
        try:
            await writer.wait_closed()
        except OSError:
            pass
        raise ConsoleError(f"本机端口 {port} 已被占用，请先关闭原来的模型服务。", 409)

    async def wait_ready(self, port, process, *, adapter=False):
        deadline = monotonic() + 60
        async with httpx.AsyncClient(trust_env=False, timeout=2) as client:
            while monotonic() < deadline and process.poll() is None:
                try:
                    response = await client.get(f"http://127.0.0.1:{port}/health")
                    response.raise_for_status()
                    body = response.json()
                    if (not adapter and body.get("status") == "ok") or (
                        adapter and body.get("status") == "ready" and body.get("model") == MODEL and body.get("lora_scale") == 1
                    ):
                        return
                except (httpx.HTTPError, ValueError, AttributeError):
                    pass
                await asyncio.sleep(0.3)
        raise ConsoleError("本机微调模型 启动失败或超时，请查看 .console/local-review-model.log 和 local-review-bridge.log。", 503)

    async def start(self):
        if self.state()["ready"]:
            return {"message": "本机微调模型已在运行。"}
        if self.state()["running"]:
            await self.stop()
        package, base, server, device = await asyncio.to_thread(self.installation)
        for port in (18082, 18083):
            await self.free_port(port)
        args = [str(server), "-m", str(base), "--lora", str(package / "deploy/code-review-final-lora-f16.gguf"),
                "--alias", MODEL, "--host", "127.0.0.1", "--port", "18082", "--gpu-layers", "all",
                "--ctx-size", "8192", "--parallel", "1", "--jinja", "--chat-template-file", str(package / "adapter/chat_template.jinja")]
        if device:
            args.extend(["--device", device])
        self.directory.mkdir(parents=True, exist_ok=True)
        try:
            with (self.directory / "local-review-model.log").open("w", encoding="utf-8") as log:
                self.model = subprocess.Popen(args, cwd=server.parent, stdin=subprocess.DEVNULL, stdout=log, stderr=log, creationflags=FLAGS)
            await self.wait_ready(18082, self.model)
            # The bridge only uses the standard library; bypass the Windows venv
            # redirector so this Popen handle owns the actual interpreter process.
            python = getattr(sys, "_base_executable", sys.executable)
            with (self.directory / "local-review-bridge.log").open("w", encoding="utf-8") as log:
                self.bridge = subprocess.Popen([python, "-X", "utf8", str(package / "deploy/reviewer_bridge.py")],
                                               cwd=package, stdin=subprocess.DEVNULL, stdout=log, stderr=log, creationflags=FLAGS)
            await self.wait_ready(18083, self.bridge, adapter=True)
            self.ready = True
            return {"message": "本机微调模型已启动，LoRA 已启用。", "model": MODEL}
        except BaseException:
            await self.stop()
            raise

    async def stop(self):
        self.ready = False
        # Only terminate Popen objects created by this console, never a PID from
        # a stale state file or an unrelated process occupying the same ports.
        for process in (self.bridge, self.model):
            if process is not None and process.poll() is None:
                process.terminate()
                try:
                    await asyncio.to_thread(process.wait, timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
                    await asyncio.to_thread(process.wait, timeout=3)
        self.bridge = self.model = None
        return {"message": "本机微调模型已停止，显存已释放。"}
