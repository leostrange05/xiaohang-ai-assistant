import asyncio
import hashlib
import ipaddress
import json
import os
import secrets
import shutil
import socket
import subprocess
import sys
from collections import OrderedDict
from datetime import UTC, datetime
from pathlib import Path
from time import monotonic
from uuid import uuid4

import httpx
import qrcode
import qrcode.image.svg

from sandbox import docker_command
from xiaohang_service.agent_access import capabilities
from xiaohang_service.devices import DeviceStore

from .config_store import ConfigStore, ConsoleError
from .tls import LocalIdentity
from .local_reviewer import LocalReviewer

FLAGS = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0


async def command(args, *, timeout=10, cwd=None):
    try:
        process = await asyncio.create_subprocess_exec(
            *args,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.STDOUT,
            cwd=cwd,
            creationflags=FLAGS,
        )
    except OSError as exc:
        raise ConsoleError("找不到所需程序或无法启动，请检查本机安装。", 503) from exc
    try:
        output, _ = await asyncio.wait_for(process.communicate(), timeout=timeout)
    except (TimeoutError, asyncio.CancelledError) as exc:
        if process.returncode is None:
            process.kill()
        await process.communicate()
        if isinstance(exc, asyncio.CancelledError):
            raise
        raise ConsoleError("操作超时，请检查相关服务是否正在启动或无响应。", 504) from exc
    return process.returncode, output.decode("utf-8", errors="replace")[-12000:]


class Runtime:
    def __init__(self, root: Path, port=8765):
        self.root = root.resolve()
        self.repo = self.root.parent
        self.port = port
        self.base = f"http://127.0.0.1:{port}"
        self.store = ConfigStore(root)
        self.directory = root / ".console"
        self.process = None
        self.control_token = secrets.token_urlsafe(32)
        self.running_fingerprint = None
        self.running_service_token = ""
        self.events = OrderedDict()
        self.job = None
        self.job_task = None
        self.last_checks = {}
        self.devices = []
        self.docker = {"checked": False, "engine": False, "image": False}
        self.lock = asyncio.Lock()
        self.pair_lock = asyncio.Lock()
        self.running_tls = False
        self._grants = None
        self._api_client = None
        self._address_cache = None
        self._address_checked = 0
        self._local_reviewer = None

    @property
    def local_reviewer(self):
        if self._local_reviewer is None:
            self._local_reviewer = LocalReviewer(self.directory)
        return self._local_reviewer

    @property
    def identity(self):
        return LocalIdentity(self.directory / "tls")

    @property
    def grants(self):
        path = self.directory / "devices.sqlite3"
        if self._grants is None or self._grants.path != path:
            self._grants = DeviceStore(path)
        return self._grants

    def network_access(self):
        return self.preferences().get("network_access") is True

    def preferences(self):
        path = self.directory / "preferences.json"
        try:
            result = json.loads(path.read_text(encoding="utf-8"))
            return result if isinstance(result, dict) else {}
        except (OSError, ValueError, AttributeError):
            return {}

    def pairing_enabled(self):
        return self.preferences().get("pairing_enabled") is True

    def save_preferences(self, values):
        self.directory.mkdir(exist_ok=True)
        temp = self.directory / "preferences.tmp"
        temp.write_text(json.dumps({**self.preferences(), **values}), encoding="utf-8")
        os.replace(temp, self.directory / "preferences.json")

    def save_network(self, enabled):
        if not isinstance(enabled, bool):
            raise ConsoleError("网络访问选项无效。")
        if self.job_task and not self.job_task.done():
            raise ConsoleError("请等待当前操作完成。", 409)
        if enabled and not self.store.load().service_token.get_secret_value():
            raise ConsoleError("请先在模型配置页保存一次配置，生成手机访问令牌。")
        self.save_preferences({"network_access": enabled})
        return {"message": "网络设置已保存。重启 API 服务后生效。"}

    def phone_addresses(self):
        if self._address_cache is None or monotonic() - self._address_checked > 15:
            try:
                addresses = socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET)
                self._address_cache = sorted(
                    {
                        item[4][0]
                        for item in addresses
                        if not item[4][0].startswith(("127.", "169.254."))
                    }
                )
            except OSError:
                self._address_cache = []
            self._address_checked = monotonic()
        scheme = "https" if self.pairing_enabled() else "http"
        return [f"{scheme}://{host}:{self.port}" for host in self._address_cache]

    async def pairing_options(self):
        interfaces = {}
        if os.name == "nt":
            try:
                _, output = await command(
                    [
                        "powershell.exe",
                        "-NoProfile",
                        "-Command",
                        "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; "
                        "@(Get-NetIPAddress -AddressFamily IPv4 | "
                        "Select-Object IPAddress,InterfaceAlias) | ConvertTo-Json -Compress",
                    ],
                    timeout=8,
                )
                rows = json.loads(output.lstrip("\ufeff"))
                for row in rows if isinstance(rows, list) else [rows]:
                    interfaces[row["IPAddress"]] = row["InterfaceAlias"]
            except (ConsoleError, ValueError, KeyError, TypeError):
                pass
        addresses = []
        self._address_checked = 0
        for url in await asyncio.to_thread(self.phone_addresses):
            host = httpx.URL(url).host
            if ipaddress.ip_address(host).is_private:
                addresses.append(
                    {"host": host, "label": f"{interfaces.get(host, '网络连接')} · {host}"}
                )
        addresses.sort(
            key=lambda a: (
                not any(x in a["label"].lower() for x in ("wi-fi", "wlan", "无线")),
                a["label"],
            )
        )
        return {
            "addresses": addresses,
            "hybrid_configured": capabilities(self.store.load())["hybrid_configured"],
        }

    def check_profile(self, profile):
        if not isinstance(profile, str) or profile not in {"cloud", "hybrid"}:
            raise ConsoleError("请选择普通 DeepSeek 或微调模型审查。")
        if profile == "hybrid" and not capabilities(self.store.load())["hybrid_configured"]:
            raise ConsoleError("微调模型审查尚未配置，请先在模型配置页填写接口和型号。")

    async def new_pairing(self, body):
        if set(body) - {"host", "profile", "quota"}:
            raise ConsoleError("配对设置字段无效。")
        host = body.get("host", "")
        if not isinstance(host, str) or host not in {
            httpx.URL(url).host for url in await asyncio.to_thread(self.phone_addresses)
        }:
            raise ConsoleError("请选择电脑当前的热点 / Wi-Fi 地址，然后生成配对码。")
        profile, quota = body.get("profile", "cloud"), body.get("quota", 100)
        self.check_profile(profile)
        self.grants.validate_policy(profile, quota)
        if self.job_task and not self.job_task.done():
            raise ConsoleError("请等待当前操作完成再生成配对码。", 409)
        async with self.pair_lock:
            try:
                self.identity.ensure()
            except (OSError, ValueError) as exc:
                raise ConsoleError(
                    "本机加密证书无法加载，请检查 .console/tls 中的证书文件。", 503
                ) from exc
            if not self.pairing_enabled():
                # Invalidate legacy shared phone credentials when device grants take over.
                self.store.save({"renew_service_token": True})
            self.save_preferences({"network_access": True, "pairing_enabled": True})
            if self.alive() and self.running_fingerprint != self.fingerprint():
                await self.stop()
            await self.start()
            pending = self.grants.issue(profile, quota)
            payload = json.dumps(
                {
                    "type": "xiaohang-pair",
                    "version": 1,
                    "base_url": f"https://{host}:{self.port}",
                    "certificate_sha256": self.identity.fingerprint(),
                    "code": pending["code"],
                    "expires_at": int(pending["expires_at"]),
                },
                separators=(",", ":"),
            )
            qr = qrcode.make(payload, image_factory=qrcode.image.svg.SvgPathImage, border=4)
            return {
                "payload": payload,
                "svg": qr.to_string().decode(),
                "expires_at": pending["expires_at"],
                "url": f"https://{host}:{self.port}",
            }

    def update_grant(self, device_id, values):
        if "profile" in values:
            current = next((d for d in self.grants.list() if d["id"] == device_id), None)
            if not current or current["profile"] != values["profile"]:
                self.check_profile(values["profile"])
        message = "设备授权已更新，立即生效。"
        if self.alive() and self.running_fingerprint != self.fingerprint():
            message += "模型配置尚有未生效的修改，请到服务概览重启 API。"
        return {"devices": self.grants.update(device_id, values), "message": message}

    async def allow_hotspot(self):
        if os.name != "nt":
            raise ConsoleError(
                "此按钮用于 Windows 防火墙，请在当前系统中允许本地网络访问服务端口。"
            )
        script = self.root / "allow-hotspot.ps1"
        program = Path(sys._base_executable).resolve()
        # Values are passed as positional arguments, never interpolated into shell source.
        wrapper = self.root / "request-hotspot.ps1"
        code, _ = await command(
            [
                "powershell.exe",
                "-NoProfile",
                "-ExecutionPolicy",
                "Bypass",
                "-File",
                str(wrapper),
                "-RuleScript",
                str(script),
                "-Program",
                str(program),
                "-Port",
                str(self.port),
            ],
            timeout=180,
        )
        if code:
            raise ConsoleError("未完成防火墙授权，请点击按钮后允许 Windows 管理员提示。", 409)
        return {"message": "已允许本地网络访问 API 端口；控制台仍然仅限本机。"}

    def alive(self):
        return self.process is not None and self.process.poll() is None

    def fingerprint(self):
        return hashlib.sha256(
            json.dumps(
                {
                    "network_access": self.network_access(),
                    "pairing_enabled": self.pairing_enabled(),
                    **{k: v for k, v in self.store.environment().items() if k.startswith("XH_")},
                },
                sort_keys=True,
            ).encode()
        ).hexdigest()

    async def call(self, path, body=None, *, method=None, control=False, timeout=None):
        headers = (
            {"X-Local-Control": self.control_token}
            if control
            else {"Authorization": "Bearer " + self.running_service_token}
        )
        if timeout is None:
            timeout = self.store.load().request_timeout_seconds + 10
        client = self._api_client
        temporary = client is None
        if temporary:
            client = httpx.AsyncClient(
                trust_env=False,
                follow_redirects=False,
                verify=self.identity.context() if self.running_tls else True,
            )
        try:
            response = await client.request(
                method or ("GET" if body is None else "POST"),
                self.base + path,
                json=body,
                headers=headers,
                timeout=timeout,
            )
            data = response.json()
        except (httpx.HTTPError, ValueError, RuntimeError) as exc:
            raise ConsoleError("API 服务无法连接或响应无效，请检查服务状态。", 503) from exc
        finally:
            if temporary:
                await client.aclose()
        if response.status_code >= 300:
            error = data.get("error", {}) if isinstance(data, dict) else {}
            error = error if isinstance(error, dict) else {}
            raise ConsoleError(
                self.store.redact(error.get("message", "API 服务拒绝请求。")), response.status_code
            )
        return data

    async def state(self):
        alive = self.alive()
        state = None
        error = ""
        if alive:
            try:
                state = await self.call("/_local/state", control=True, timeout=2)
                for row in reversed(state["events"]):
                    self.events[row["id"]] = row
                while len(self.events) > 200:
                    self.events.popitem(last=False)
            except ConsoleError as exc:
                error = exc.message
        return {
            "running": alive,
            "ready": state is not None,
            "error": error,
            "url": self.base,
            "port": self.port,
            "needs_restart": alive and self.running_fingerprint != self.fingerprint(),
            "api": state,
            "events": list(reversed(self.events.values())),
            "job": self.job,
            "checks": self.last_checks,
            "devices": self.devices,
            "docker": self.docker,
            "local_reviewer": self.local_reviewer.state(),
            "apk_available": self.apk().is_file(),
            "network_access": self.network_access(),
            "phone_addresses": await asyncio.to_thread(self.phone_addresses)
            if self.network_access()
            else [],
            "paired_devices": self.grants.list(),
            "pairing_active": self.grants.pairing_active(),
            "pairing_enabled": self.pairing_enabled(),
        }

    async def start(self):
        async with self.lock:
            if self.alive():
                return {"message": "API 服务已在运行。"}
            self.directory.mkdir(exist_ok=True)
            try:
                _, writer = await asyncio.wait_for(
                    asyncio.open_connection("127.0.0.1", self.port), timeout=0.5
                )
            except (OSError, TimeoutError):
                pass
            else:
                writer.close()
                try:
                    await writer.wait_closed()
                except OSError:
                    pass
                raise ConsoleError(
                    f"端口 {self.port} 已被其他进程占用；控制台不会停止外部服务。", 409
                )
            env = self.store.environment()
            if self.network_access() and not env["XH_SERVICE_TOKEN"]:
                raise ConsoleError("网络访问需要服务访问令牌，请先保存配置。")
            env["XH_CONSOLE_CONTROL_TOKEN"] = self.control_token
            self.running_tls = self.pairing_enabled()
            self.base = f"{'https' if self.running_tls else 'http'}://127.0.0.1:{self.port}"
            tls_args = []
            if self.running_tls:
                self.identity.ensure()
                env["XH_DEVICE_DB"] = str(self.grants.path)
                tls_args = [
                    "--ssl-certfile",
                    str(self.identity.cert),
                    "--ssl-keyfile",
                    str(self.identity.key),
                ]
            self.running_service_token = env["XH_SERVICE_TOKEN"]
            self.running_fingerprint = self.fingerprint()
            with (self.directory / "service.log").open("w", encoding="utf-8") as log:
                self.process = subprocess.Popen(
                    [
                        sys.executable,
                        "-m",
                        "xiaohang_service",
                        "--port",
                        str(self.port),
                        "--host",
                        "0.0.0.0" if self.network_access() else "127.0.0.1",
                        *tls_args,
                    ],
                    cwd=self.root,
                    env=env,
                    stdout=log,
                    stderr=log,
                    creationflags=FLAGS,
                )
            # Reuse loopback connections / TLS state across status polls. Recreating
            # SSL contexts on every poll can starve concurrent restart checks on Windows.
            if self._api_client:
                await self._api_client.aclose()
            self._api_client = httpx.AsyncClient(
                trust_env=False,
                follow_redirects=False,
                verify=self.identity.context() if self.running_tls else True,
            )
            deadline = monotonic() + 12
            while monotonic() < deadline and self.alive():
                try:
                    state = await self.call("/_local/state", control=True, timeout=0.5)
                    if state.get("application") == "xiaohang-api":
                        self.last_checks.clear()
                        return {"message": "API 服务已启动。"}
                except ConsoleError:
                    pass
                await asyncio.sleep(0.15)
            await self._stop()
            raise ConsoleError("服务启动失败，检查配置或打开启动日志查看原因。", 503)

    async def _stop(self):
        if self.alive():
            try:
                await self.state()
            except ConsoleError:
                pass  # A manually broken config must never prevent stopping our child.
            proc = self.process
            try:
                await self.call("/_local/shutdown", {}, control=True, timeout=1)
            except ConsoleError:
                pass
            try:
                await asyncio.to_thread(proc.wait, timeout=25)
            except subprocess.TimeoutExpired:
                # Windows venv python.exe can be a redirector. Terminating only that
                # PID leaves the actual interpreter briefly listening on the port.
                # Only kill the tree of the still-live Popen object we created.
                if os.name == "nt" and proc.poll() is None:
                    await command(["taskkill.exe", "/PID", str(proc.pid), "/T", "/F"], timeout=5)
                elif proc.poll() is None:
                    proc.kill()
                await asyncio.to_thread(proc.wait, timeout=3)
        for row in self.events.values():
            if row["status"] == "running":
                row.update(status="failed", error_code="service_stopped")
        self.process = None
        client, self._api_client = self._api_client, None
        if client:
            await client.aclose()

    async def stop(self):
        async with self.lock:
            await self._stop()
        return {"message": "API 服务已停止，控制台仍可使用。"}

    async def restart(self):
        await self.stop()
        return await self.start()

    def start_job(self, label, action):
        if self.pair_lock.locked():
            raise ConsoleError("正在生成配对码，请稍后再操作。", 409)
        if self.job_task and not self.job_task.done():
            raise ConsoleError("请等待当前操作完成。", 409)
        self.job = {
            "id": uuid4().hex,
            "label": label,
            "status": "running",
            "result": None,
            "message": "正在处理…",
            "started": datetime.now(UTC).isoformat(),
        }
        job = self.job

        async def run():
            try:
                job["result"] = await action()
                job["status"] = "success"
                job["message"] = job["result"].get("message", "操作完成。")
            except ConsoleError as exc:
                job.update(status="failed", message=self.store.redact(exc.message))
            except asyncio.CancelledError:
                job.update(status="failed", message="操作已取消。")
                raise
            except Exception:
                job.update(status="failed", message="操作失败，请检查配置和相关服务。")

        self.job_task = asyncio.create_task(run())
        return {"job_id": job["id"]}

    async def cancel_job(self):
        if self.job_task and not self.job_task.done():
            self.job_task.cancel()
            await asyncio.gather(self.job_task, return_exceptions=True)
        # The job may finish between the last UI poll and this click. The button
        # explicitly promises to stop the API, including that completion race.
        await self.stop()
        return {"message": "操作已取消，API 服务已停止。"}

    def require_api(self):
        if not self.alive():
            raise ConsoleError("请先启动 API 服务。", 409)
        if self.running_fingerprint != self.fingerprint():
            raise ConsoleError("配置已修改，请先重启 API 服务使其生效。", 409)

    async def model_test(self, target):
        self.require_api()
        role = "reviewer" if target == "review" else "analyst"
        profile = "hybrid" if target == "review" else "cloud"
        body = {
            "role": role,
            "profile": profile,
            "language": "Python",
            "max_tokens": 512,
            "instruction": "简短验证当前角色，按要求返回 JSON。",
            "context": json.dumps(
                {
                    "requirement": "输出整数 1",
                    "previous_stages": {"generator": {"code": "print(1)"}},
                }
            ),
        }
        try:
            result = await self.call("/v1/agent", body)
        except ConsoleError:
            self.last_checks[target] = {"ok": False, "at": datetime.now(UTC).isoformat()}
            raise
        self.last_checks[target] = {
            "ok": True,
            "at": datetime.now(UTC).isoformat(),
            "model": result["model"],
        }
        return {"message": f"测试成功 · {result['model']}", "content": result["content"]}

    async def workflow(self, body):
        self.require_api()
        if body.get("profile") not in {"cloud", "hybrid"} or body.get("language") not in {
            "C",
            "Python",
        }:
            raise ConsoleError("请选择有效的模式和语言。")
        requirement = body.get("requirement", "")
        if not isinstance(requirement, str) or not requirement.strip() or len(requirement) > 8000:
            raise ConsoleError("请输入 1–8000 字的需求。")
        previous, stages = {}, []
        for role in ("analyst", "generator", "reviewer", "reviser"):
            result = await self.call(
                "/v1/agent",
                {
                    "role": role,
                    "profile": body["profile"],
                    "language": body["language"],
                    "instruction": "完成当前阶段，返回完整结构化结果。",
                    "context": json.dumps(
                        {
                            "requirement": requirement,
                            "language": body["language"],
                            "previous_stages": previous,
                        },
                        ensure_ascii=False,
                    ),
                },
            )
            previous[role] = json.loads(result["content"])
            stages.append({"role": role, "model": result["model"], "result": previous[role]})
            if self.job:
                self.job["message"] = f"已完成 {len(stages)}/4 个阶段"
        return {"message": "四阶段测试完成，请核对生成代码与审查内容。", "stages": stages}

    async def models(self, target, draft=None):
        config = self.store.load()
        draft = draft or {}
        if set(draft) - {"base", "key"}:
            raise ConsoleError("模型列表参数无效。")
        base = draft.get("base") or (
            config.review_api_base_url if target == "review" else config.api_base_url
        )
        saved_key = config.review_api_key if target == "review" else config.api_key
        key = draft.get("key") or saved_key.get_secret_value()
        if (
            not isinstance(base, str)
            or not isinstance(key, str)
            or any(c in key for c in "\r\n")
            or len(key) > 2048
        ):
            raise ConsoleError("地址或密钥格式无效。")
        if not base or (target != "review" and not key):
            raise ConsoleError("请先填写接口地址和密钥；型号可稍后填写。")
        try:
            url = httpx.URL(base)
        except httpx.InvalidURL as exc:
            raise ConsoleError("接口基础地址无效。") from exc
        if (
            url.userinfo
            or url.query
            or url.fragment
            or url.path.rstrip("/").endswith(("/models", "/chat/completions"))
        ):
            raise ConsoleError("请填写基础地址，不含具体接口、凭据或查询参数。")
        if target == "cloud" and (url.scheme != "https" or url.host != "api.deepseek.com"):
            raise ConsoleError("DeepSeek 使用官方 HTTPS 基础地址。")
        if (
            url.scheme not in {"http", "https"}
            or not url.host
            or (url.scheme == "http" and url.host not in {"localhost", "127.0.0.1", "::1"})
        ):
            raise ConsoleError("远程接口使用 HTTPS；本机推理服务可使用回环 HTTP。")
        headers = {"Authorization": "Bearer " + key} if key else {}
        try:
            async with httpx.AsyncClient(
                trust_env=config.trust_env, follow_redirects=False, timeout=15
            ) as client:
                response = await client.get(base.rstrip("/") + "/models", headers=headers)
            if response.status_code in {401, 403}:
                raise ConsoleError("模型列表鉴权失败，请检查已保存密钥。")
            if response.status_code >= 300:
                raise ConsoleError("接口暂不可用或不支持模型列表，仍可手动填写型号。")
            decoded = response.json()
            if not isinstance(decoded, dict):
                raise ValueError()
            data = decoded["data"]
            if not isinstance(data, list):
                raise ValueError()
            ids = list(
                dict.fromkeys(
                    item["id"].strip()
                    for item in data
                    if isinstance(item, dict)
                    and isinstance(item.get("id"), str)
                    and item["id"].strip()
                )
            )
            return {"models": ids, "message": f"获取到 {len(ids)} 个模型；请选支持对话的型号。"}
        except (httpx.HTTPError, ValueError, KeyError) as exc:
            raise ConsoleError("获取模型列表失败，仍可手动填写型号。") from exc

    def adb(self):
        sdk = self.repo.parent / "local-runtime/android-sdk/platform-tools/adb.exe"
        choices = [str(sdk), shutil.which("adb")]
        for env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
            if os.getenv(env):
                choices.append(str(Path(os.environ[env]) / "platform-tools/adb.exe"))
        for path in choices:
            if path and Path(path).is_file():
                return path
        raise ConsoleError("未找到 Android platform-tools / adb。", 503)

    def apk(self):
        return self.repo / "android-app/app/build/outputs/apk/debug/app-debug.apk"

    async def refresh_devices(self):
        code, out = await command([self.adb(), "devices", "-l"])
        if code:
            raise ConsoleError("无法读取设备，请检查 ADB。", 503)
        self.devices = []
        for line in out.splitlines():
            parts = line.split()
            if len(parts) >= 2 and parts[1] in {"device", "unauthorized", "offline"}:
                self.devices.append(
                    {
                        "serial": parts[0],
                        "state": parts[1],
                        "model": next((p[6:] for p in parts if p.startswith("model:")), parts[0]),
                    }
                )
        return {
            "devices": self.devices,
            "message": "设备列表已刷新。"
            if self.devices
            else "未检测到手机，请连接 USB 并授权调试。",
        }

    async def device_action(self, serial, action):
        await self.refresh_devices()
        if not any(d["serial"] == serial and d["state"] == "device" for d in self.devices):
            raise ConsoleError("设备未连接或尚未授权 USB 调试。")
        operations = {
            "connect": ["reverse", f"tcp:{self.port}", f"tcp:{self.port}"],
            "disconnect": ["reverse", "--remove", f"tcp:{self.port}"],
            "install": ["install", "-r", str(self.apk())],
            "open": ["shell", "am", "start", "-n", "edu.xiaohang.assistant/.MainActivity"],
        }
        if action not in operations:
            raise ConsoleError("设备操作无效。")
        if action == "install" and not self.apk().is_file():
            raise ConsoleError("没有找到已构建 APK，请先构建 Android 工程。")
        code, out = await command([self.adb(), "-s", serial, *operations[action]], timeout=120)
        if code or "Error" in out or "Failure" in out:
            raise ConsoleError("设备操作失败：" + out[-500:])
        return {"message": "操作完成。手机服务地址：" + self.base}

    def docker_exe(self):
        path = shutil.which("docker")
        if path:
            return path
        candidate = (
            Path(os.getenv("ProgramFiles", "C:/Program Files"))
            / "Docker/Docker/resources/bin/docker.exe"
        )
        if candidate.is_file():
            return str(candidate)
        raise ConsoleError("未安装 Docker Desktop 或 docker 命令不可用。", 503)

    async def check_docker(self):
        self.docker = {"checked": True, "engine": False, "image": False}
        code, _ = await command(
            self.docker_args("info", "--format", "{{.ServerVersion}}"), timeout=15
        )
        if code:
            return {"message": "Docker 引擎未就绪，请启动 Docker Desktop。", **self.docker}
        self.docker["engine"] = True
        code, _ = await command(
            self.docker_args("image", "inspect", "xiaohang-runner:local"), timeout=15
        )
        self.docker["image"] = code == 0
        return {
            "message": "Docker 和运行镜像已就绪。"
            if code == 0
            else "Docker 已运行，需要准备运行镜像。",
            **self.docker,
        }

    async def start_docker(self):
        exe = (
            Path(os.getenv("ProgramFiles", "C:/Program Files")) / "Docker/Docker/Docker Desktop.exe"
        )
        if not exe.is_file():
            raise ConsoleError("未找到 Docker Desktop，请先安装。")
        subprocess.Popen([str(exe)], creationflags=FLAGS)
        return {"message": "已请求启动 Docker Desktop，稍后点击检查环境。"}

    async def build_runner(self):
        target = (
            "runner" if os.name == "nt" and self.store.load().docker_wsl_distribution
            else str(self.root / "runner")
        )
        code, out = await command(
            self.docker_args("build", "-t", "xiaohang-runner:local", target),
            timeout=900,
            cwd=self.root,
        )
        if code:
            raise ConsoleError("构建运行镜像失败：" + out[-1500:])
        return await self.check_docker()

    def docker_args(self, *arguments):
        return docker_command(
            *arguments,
            distribution=self.store.load().docker_wsl_distribution,
            executable=self.docker_exe(),
        )

    async def execute(self, body):
        self.require_api()
        result = await self.call("/v1/execute", body)
        return {"message": "执行结束；请检查退出码及输出。", "execution": result}

    async def clear_events(self):
        if self.alive():
            await self.call("/_local/events", method="DELETE", control=True)
        self.events.clear()
        return {"message": "调用记录已清空。"}

    async def close(self):
        if self.job_task and not self.job_task.done():
            self.job_task.cancel()
            await asyncio.gather(self.job_task, return_exceptions=True)
        await self.stop()
        if self._grants:
            self.grants.cancel_pairing()
        if self._local_reviewer:
            await self.local_reviewer.stop()
