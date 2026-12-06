import ipaddress
import secrets
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles

from xiaohang_service.errors import ServiceError

from .config_store import ConsoleError
from .runtime import Runtime


def create_console(runtime: Runtime, token: str, *, port=18765, instance="", testing=False):
    origin = f"http://127.0.0.1:{port}"
    static = Path(__file__).parent / "static"

    @asynccontextmanager
    async def lifespan(app):
        yield
        await runtime.close()

    app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)
    app.state.runtime = runtime

    @app.middleware("http")
    async def local_guard(request: Request, call_next):
        try:
            local = ipaddress.ip_address(request.client.host).is_loopback
        except ValueError:
            local = testing and request.client.host == "testclient"
        if not local or request.headers.get("host") != f"127.0.0.1:{port}":
            return JSONResponse({"error": "控制台仅允许本机访问。"}, status_code=403)
        supplied_origin = request.headers.get("origin")
        if supplied_origin and supplied_origin != origin:
            return JSONResponse({"error": "不接受其他网页的请求。"}, status_code=403)
        if request.url.path.startswith("/api/"):
            supplied = request.headers.get("X-Console-Token", "")
            if not secrets.compare_digest(supplied.encode(), token.encode()):
                return JSONResponse(
                    {"error": "控制台会话已过期，请重新运行启动控制台。"}, status_code=401
                )
            if request.method not in {"GET", "HEAD"}:
                if supplied_origin != origin or "application/json" not in request.headers.get(
                    "content-type", ""
                ):
                    return JSONResponse({"error": "请求来源或格式无效。"}, status_code=403)
                if len(await request.body()) > 96 * 1024:
                    return JSONResponse({"error": "请求内容过长。"}, status_code=413)
        try:
            response = await call_next(request)
        except Exception:
            response = JSONResponse({"error": "控制台操作失败，请检查本机环境。"}, status_code=500)
        response.headers.update(
            {
                "Cache-Control": "no-store",
                "X-Content-Type-Options": "nosniff",
                "Referrer-Policy": "no-referrer",
                "Content-Security-Policy": (
                    "default-src 'self'; script-src 'self'; style-src 'self'; "
                    "img-src 'self' blob:; connect-src 'self'; frame-ancestors 'none'; "
                    "base-uri 'none'; form-action 'self'"
                ),
            }
        )
        return response

    @app.exception_handler(ConsoleError)
    async def console_error(request, exc):
        return JSONResponse({"error": runtime.store.redact(exc.message)}, status_code=exc.status)

    @app.exception_handler(ServiceError)
    async def grant_error(request, exc):
        return JSONResponse({"error": exc.message}, status_code=exc.status)

    @app.exception_handler(RequestValidationError)
    async def validation_error(request, exc):
        return JSONResponse({"error": "请求字段或格式无效。"}, status_code=422)

    @app.get("/")
    async def index():
        return FileResponse(static / "index.html")

    @app.get("/health")
    async def health():
        return {"application": "xiaohang-console", "instance": instance}

    @app.get("/api/state")
    async def state():
        return await runtime.state()

    @app.get("/api/config")
    async def config():
        return runtime.store.public()

    @app.post("/api/config")
    async def save_config(body: dict):
        if runtime.pair_lock.locked() or (runtime.job_task and not runtime.job_task.done()):
            raise ConsoleError("当前操作尚未完成，请稍后保存配置。", 409)
        result = runtime.store.save(body)
        runtime.last_checks.clear()
        return {
            "config": result,
            "message": "配置已保存。"
            + ("请重启 API 服务生效。" if runtime.alive() else "可以启动 API 服务。"),
        }

    @app.post("/api/service-token")
    async def service_token():
        value = runtime.store.load().service_token.get_secret_value()
        if not value:
            raise ConsoleError("请先保存配置，控制台会生成服务访问令牌。")
        return {"token": value}

    @app.get("/api/pairing/options")
    async def pairing_options():
        return await runtime.pairing_options()

    @app.post("/api/pairing")
    async def pairing(body: dict):
        return await runtime.new_pairing(body)

    @app.delete("/api/pairing")
    async def cancel_pairing():
        runtime.grants.cancel_pairing()
        return {"message": "配对码已作废。"}

    @app.patch("/api/grants/{device_id}")
    async def update_grant(device_id: str, body: dict):
        return runtime.update_grant(device_id, body)

    @app.delete("/api/grants/{device_id}")
    async def revoke_grant(device_id: str):
        runtime.grants.revoke(device_id)
        return {"message": "已解除绑定，这台手机的原有凭据立即失效。"}

    @app.post("/api/firewall")
    async def firewall():
        return runtime.start_job("允许热点访问", runtime.allow_hotspot)

    @app.post("/api/network")
    async def network(body: dict):
        if set(body) != {"enabled"}:
            raise ConsoleError("网络设置字段无效。")
        return runtime.save_network(body["enabled"])

    @app.post("/api/service/{action}")
    async def service_action(action: str):
        operations = {"start": runtime.start, "stop": runtime.stop, "restart": runtime.restart}
        if action not in operations:
            raise ConsoleError("服务操作无效。")
        return runtime.start_job(
            {"start": "启动服务", "stop": "停止服务", "restart": "重启服务"}[action],
            operations[action],
        )

    @app.post("/api/models/{target}")
    async def models(target: str, body: dict):
        if target not in {"cloud", "review"}:
            raise ConsoleError("模型来源无效。")
        return await runtime.models(target, body)

    @app.post("/api/test/{target}")
    async def test_model(target: str):
        if target not in {"cloud", "review"}:
            raise ConsoleError("模型来源无效。")
        return runtime.start_job(
            "测试 " + ("微调模型审查" if target == "review" else "DeepSeek"),
            lambda: runtime.model_test(target),
        )

    @app.post("/api/local-review/{action}")
    async def local_review(action: str):
        operations = {"start": runtime.local_reviewer.start, "stop": runtime.local_reviewer.stop}
        if action not in operations:
            raise ConsoleError("本机模型操作无效。")
        if action == "stop" and runtime.alive():
            state = await runtime.call("/_local/state", control=True, timeout=2)
            if state.get("in_flight", 0):
                raise ConsoleError("当前有模型请求正在处理，请完成后再停止 4B。", 409)
        return runtime.start_job("启动本机微调模型" if action == "start" else "停止本机微调模型", operations[action])

    @app.post("/api/workflow")
    async def workflow(body: dict):
        return runtime.start_job("四阶段测试", lambda: runtime.workflow(body))

    @app.post("/api/cancel")
    async def cancel():
        return await runtime.cancel_job()

    @app.post("/api/devices/refresh")
    async def devices():
        return runtime.start_job("检测手机", runtime.refresh_devices)

    @app.post("/api/devices/{action}")
    async def device(action: str, body: dict):
        serial = body.get("serial", "")
        if not isinstance(serial, str) or len(serial) > 200:
            raise ConsoleError("设备标识无效。")
        if action not in {"connect", "disconnect", "install", "open"}:
            raise ConsoleError("设备操作无效。")
        return runtime.start_job("手机操作", lambda: runtime.device_action(serial, action))

    @app.get("/api/apk")
    async def apk():
        if not runtime.apk().is_file():
            raise ConsoleError("请先构建 Android APK。", 404)
        return FileResponse(runtime.apk(), filename="xiaohang-debug.apk")

    @app.post("/api/docker/{action}")
    async def docker(action: str):
        operations = {
            "check": runtime.check_docker,
            "start": runtime.start_docker,
            "build": runtime.build_runner,
        }
        if action not in operations:
            raise ConsoleError("运行环境操作无效。")
        labels = {"check": "检查运行环境", "start": "启动 Docker", "build": "准备运行镜像"}
        return runtime.start_job(labels[action], operations[action])

    @app.post("/api/execute")
    async def execute(body: dict):
        return runtime.start_job("隔离执行", lambda: runtime.execute(body))

    @app.delete("/api/events")
    async def clear_events():
        return await runtime.clear_events()

    @app.get("/api/log")
    async def log():
        path = runtime.directory / "service.log"
        text = (
            path.read_text(encoding="utf-8", errors="replace")[-16000:]
            if path.exists()
            else "尚无启动日志。"
        )
        return {"text": runtime.store.redact(text)}

    @app.post("/api/exit")
    async def exit_console():
        import asyncio

        shutdown = getattr(app.state, "shutdown", None)
        if shutdown is None:
            raise ConsoleError("此测试会话不支持退出进程。", 409)
        await runtime.close()
        asyncio.get_running_loop().call_later(0.5, shutdown)
        return {"message": "API 服务和控制台已关闭。"}

    app.mount("/assets", StaticFiles(directory=static), name="assets")
    return app
