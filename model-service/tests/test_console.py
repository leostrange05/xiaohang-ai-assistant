"""Console boundaries and integration; no real model, phone or Docker required."""

import asyncio
import json
import socket
import sys
from pathlib import Path
from unittest.mock import AsyncMock, patch

import httpx
import pytest
from fastapi.testclient import TestClient
from test_access_bridge import AUTH, FixtureProvider, payload, settings

from xiaohang_console.app import create_console
from xiaohang_console.config_store import ConfigStore, ConsoleError
from xiaohang_console.runtime import Runtime, command
from xiaohang_service.app import create_app
from xiaohang_service.errors import ServiceError

ORIGIN = "http://127.0.0.1:18765"
ADMIN = {"X-Console-Token": "console-test-token", "Origin": ORIGIN}
ROOT = Path(__file__).resolve().parents[1]


def test_config_round_trip_preserves_secret_and_ignores_shell(tmp_path, monkeypatch):
    monkeypatch.setenv("XH_API_KEY", "unrelated-shell-secret")
    monkeypatch.setenv("XH_MODEL_NAME", "unrelated-shell-model")
    store = ConfigStore(tmp_path)
    assert store.load().model_name == ""
    public = store.save({"api_key": "key-$value-'quoted", "model_name": "test-model"})
    assert public["api_key_set"] and public["service_token_set"]
    assert "key-$value" not in json.dumps(public)
    assert "api_key" not in public and "service_token" not in public
    token = store.load().service_token.get_secret_value()
    store.save({"api_key": "", "max_requests": 17})
    assert store.load().api_key.get_secret_value() == "key-$value-'quoted"
    assert store.environment()["XH_MODEL_NAME"] == "test-model"
    assert store.environment()["XH_MAX_REQUESTS"] == "17"
    assert store.load().service_token.get_secret_value() == token
    assert store.redact("key-$value-'quoted " + token) == "[hidden] [hidden]"
    store.save({"clear_api_key": True, "renew_service_token": True})
    assert not store.public()["api_key_set"]
    assert store.load().service_token.get_secret_value() != token


@pytest.mark.parametrize(
    "values",
    [
        {"api_key": "secret\nXH_RUNNER_ENABLED=true"},
        {"max_requests": 0},
        {"max_output_tokens": 99999},
        {"review_api_base_url": "http://127.0.0.1:18081/v1"},
        {"api_base_url": "https://relay.example/v1"},
        {"api_base_url": "https://api.deepseek.com?key=hidden"},
        {"provider": "mock"},
        {"clear_api_key": "true"},
    ],
)
def test_invalid_config_is_atomic_and_does_not_echo_secrets(tmp_path, values):
    store = ConfigStore(tmp_path)
    store.save({"api_key": "keep-this-key"})
    before = store.path.read_bytes()
    with pytest.raises(ConsoleError) as exc:
        store.save(values)
    assert "keep-this-key" not in str(exc.value) and "secret\n" not in str(exc.value)
    assert store.path.read_bytes() == before
    assert not list(tmp_path.glob(".env-write-*"))


def test_partial_setup_does_not_claim_real_model_is_configured(tmp_path):
    store = ConfigStore(tmp_path)
    assert store.save({"api_key": "fixture-key"})["provider"] == "mock"
    store.save({"model_name": "test-model"})
    assert store.load().provider == "openai_compatible"


@pytest.fixture
def console(tmp_path):
    runtime = Runtime(tmp_path)
    app = create_console(runtime, "console-test-token", testing=True)
    with TestClient(app, base_url=ORIGIN) as client:
        yield client, runtime


def test_console_session_host_origin_and_local_peer_guards(console):
    client, runtime = console
    assert client.get("/health").status_code == 200
    assert "console-test-token" not in client.get("/").text
    assert client.get("/api/config").status_code == 401
    assert client.get("/api/config", headers={**ADMIN, "Host": "attacker.test"}).status_code == 403
    assert (
        client.get("/api/config", headers={**ADMIN, "Origin": "https://evil.test"}).status_code
        == 403
    )
    assert (
        client.post(
            "/api/config", json={}, headers={"X-Console-Token": "console-test-token"}
        ).status_code
        == 403
    )
    assert client.post("/api/config", content="{}", headers=ADMIN).status_code == 403
    oversized = client.post("/api/config", json={"key": "a" * 100_000}, headers=ADMIN)
    assert oversized.status_code == 413
    with TestClient(
        create_console(runtime, "console-test-token"), base_url=ORIGIN, client=("192.0.2.1", 443)
    ) as remote:
        assert remote.get("/health").status_code == 403


def test_console_save_token_clear_and_security_headers(console):
    client, _ = console
    response = client.post("/api/config", json={"api_key": "my-test-key"}, headers=ADMIN)
    assert response.status_code == 200
    assert "my-test-key" not in response.text
    assert response.json()["config"]["api_key_set"]
    assert "frame-ancestors 'none'" in response.headers["content-security-policy"]
    token = client.post("/api/service-token", json={}, headers=ADMIN).json()["token"]
    assert len(token) >= 24
    assert token not in client.get("/api/config", headers=ADMIN).text
    assert client.post("/api/config", json={"api_key": []}, headers=ADMIN).status_code == 400
    assert (
        client.post(
            "/api/config", content="[]", headers={**ADMIN, "Content-Type": "application/json"}
        ).status_code
        == 422
    )


def test_network_requires_token_and_marks_service_config_change(console, monkeypatch):
    client, runtime = console
    assert client.post("/api/network", json={"enabled": True}, headers=ADMIN).status_code == 400
    runtime.store.save({})
    old = runtime.fingerprint()
    assert client.post("/api/network", json={"enabled": True}, headers=ADMIN).status_code == 200
    assert runtime.network_access() and runtime.fingerprint() != old
    monkeypatch.setattr(
        socket,
        "getaddrinfo",
        lambda *a: [(0, 0, 0, "", ("192.168.1.5", 0)), (0, 0, 0, "", ("127.0.0.1", 0))],
    )
    assert runtime.phone_addresses() == ["http://192.168.1.5:8765"]
    assert client.post("/api/network", json={"enabled": "true"}, headers=ADMIN).status_code == 400


def test_model_catalog_uses_unsaved_credentials_without_saving_or_redirecting(tmp_path):
    runtime = Runtime(tmp_path)
    async_client = httpx.AsyncClient
    calls = []

    def handler(request):
        calls.append(request)
        return httpx.Response(
            200,
            json={
                "data": [{"id": "model-b"}, {"id": "model-a"}, {"id": "model-b"}, {"id": ""}, {}]
            },
        )

    def client_factory(**kwargs):
        assert kwargs["follow_redirects"] is False
        return async_client(transport=httpx.MockTransport(handler), **kwargs)

    with patch("xiaohang_console.runtime.httpx.AsyncClient", side_effect=client_factory):
        result = asyncio.run(
            runtime.models(
                "cloud", {"base": "https://api.deepseek.com/v1", "key": "draft-only-key"}
            )
        )
        assert result["models"] == ["model-b", "model-a"]
        assert str(calls[0].url) == "https://api.deepseek.com/v1/models"
        assert calls[0].headers["Authorization"] == "Bearer draft-only-key"
        assert not runtime.store.path.exists()
        # Review list can be fetched before the paired model ID has been filled/saved.
        asyncio.run(runtime.models("review", {"base": "http://127.0.0.1:18081/v1"}))
        assert "authorization" not in calls[1].headers


@pytest.mark.parametrize(
    "response",
    [
        httpx.Response(401, text="private-key"),
        httpx.Response(302, headers={"Location": "https://untrusted.example"}),
        httpx.Response(404),
        httpx.Response(200, json={"data": "invalid"}),
        httpx.Response(200, text="private-key"),
    ],
)
def test_catalog_errors_hide_upstream_body_and_allow_manual_entry(tmp_path, response):
    client_type = httpx.AsyncClient
    with patch(
        "xiaohang_console.runtime.httpx.AsyncClient",
        side_effect=lambda **kw: client_type(
            transport=httpx.MockTransport(lambda r: response), **kw
        ),
    ):
        with pytest.raises(ConsoleError) as exc:
            asyncio.run(Runtime(tmp_path).models("cloud", {"key": "private-key"}))
        assert "private-key" not in str(exc.value)


@pytest.mark.parametrize(
    "base",
    [
        "https://relay.example",
        "http://api.deepseek.com",
        "https://api.deepseek.com/chat/completions",
        "https://api.deepseek.com/models",
        "https://api.deepseek.com?key=x",
    ],
)
def test_catalog_invalid_destination_rejected_before_request(tmp_path, base):
    with patch("xiaohang_console.runtime.httpx.AsyncClient") as client:
        with pytest.raises(ConsoleError):
            asyncio.run(Runtime(tmp_path).models("cloud", {"base": base, "key": "private-key"}))
        client.assert_not_called()


def test_activity_records_both_outcomes_and_separates_phone_and_admin_credentials():
    provider = FixtureProvider("fixture-model")
    app = create_app(settings(), provider, control_token="private-control")
    with TestClient(app) as client:
        assert client.get("/_local/state", headers=AUTH).status_code == 404
        assert (
            client.get("/_local/state", headers={"X-Local-Control": "team-token"}).status_code
            == 404
        )
        body = payload()
        body["context"] = json.dumps({"requirement": "private-code-and-prompt"})
        assert client.post("/v1/agent", headers=AUTH, json=body).status_code == 200
        provider.failure = ServiceError(
            "upstream_unreachable", "bad secret test-only-key", 502, True
        )
        assert client.post("/v1/agent", headers=AUTH, json=body).status_code == 502
        state = client.get("/_local/state", headers={"X-Local-Control": "private-control"})
        rows = state.json()["events"]
        assert [r["status"] for r in rows] == ["failed", "success"]
        assert rows[1]["model"] == "fixture-model"
        assert rows[1]["role"] == "analyst"
        for secret in ("private-code-and-prompt", "test-only-key", "team-token", "private-control"):
            assert secret not in state.text
        client.delete("/_local/events", headers={"X-Local-Control": "private-control"})
        assert not client.get(
            "/_local/state", headers={"X-Local-Control": "private-control"}
        ).json()["events"]


@pytest.mark.parametrize("profile", ["cloud", "hybrid"])
def test_console_workflow_reaches_real_service_contract_with_correct_stage_routing(
    tmp_path, profile
):
    runtime = Runtime(tmp_path)
    cloud, review = FixtureProvider("cloud-fixture"), FixtureProvider("4b-fixture")
    with TestClient(create_app(settings(), cloud, review)) as client:

        async def forward(path, body=None, **kwargs):
            response = client.post(path, json=body, headers=AUTH)
            assert response.status_code == 200, response.text
            return response.json()

        with (
            patch.object(runtime, "require_api"),
            patch.object(runtime, "call", side_effect=forward),
        ):
            result = asyncio.run(
                runtime.workflow(
                    {"profile": profile, "language": "Python", "requirement": "打印 1"}
                )
            )
    assert [r["role"] for r in result["stages"]] == ["analyst", "generator", "reviewer", "reviser"]
    assert [r["model"] for r in result["stages"]] == [
        "cloud-fixture",
        "cloud-fixture",
        "4b-fixture" if profile == "hybrid" else "cloud-fixture",
        "cloud-fixture",
    ]
    assert len(review.calls) == (1 if profile == "hybrid" else 0)
    context = json.loads(cloud.calls[-1][1]["content"])
    assert set(context["previous_stages"]) == {"analyst", "generator", "reviewer"}


def test_failed_workflow_stops_without_continuing_or_falling_back(tmp_path):
    runtime = Runtime(tmp_path)

    async def fail(*args, **kwargs):
        raise ConsoleError("upstream unavailable", 502)

    with (
        patch.object(runtime, "require_api"),
        patch.object(runtime, "call", side_effect=fail) as call,
    ):
        with pytest.raises(ConsoleError):
            asyncio.run(
                runtime.workflow({"profile": "hybrid", "language": "C", "requirement": "hello"})
            )
        assert call.call_count == 1


def test_adb_device_selection_never_accepts_arbitrary_serial_or_shell(tmp_path):
    runtime = Runtime(tmp_path, port=9876)
    calls = []

    async def fake_command(args, **kwargs):
        calls.append(args)
        if args[1:] == ["devices", "-l"]:
            return (
                0,
                "List of devices attached\nphone-A device model:Pixel_8\nphone-B unauthorized\n",
            )
        return 0, "ok"

    with (
        patch.object(runtime, "adb", return_value="adb.exe"),
        patch("xiaohang_console.runtime.command", side_effect=fake_command),
    ):
        asyncio.run(runtime.device_action("phone-A", "connect"))
        assert calls[-1] == ["adb.exe", "-s", "phone-A", "reverse", "tcp:9876", "tcp:9876"]
        with pytest.raises(ConsoleError):
            asyncio.run(runtime.device_action("phone-B", "open"))
        with pytest.raises(ConsoleError):
            asyncio.run(runtime.device_action("phone-A; arbitrary-command", "open"))
        assert len(calls) == 4  # 3 inventories, only 1 actual operation.


def test_docker_commands_are_scoped_to_runner_and_fail_readably(tmp_path):
    runtime = Runtime(tmp_path)
    calls = []

    async def fake_command(args, **kwargs):
        calls.append((args, kwargs))
        return 0, "ok"

    with (
        patch.object(runtime, "docker_exe", return_value="docker.exe"),
        patch("xiaohang_console.runtime.command", side_effect=fake_command),
    ):
        result = asyncio.run(runtime.build_runner())
        assert result["engine"] and result["image"]
        assert calls[0][0] == [
            "docker.exe",
            "build",
            "-t",
            "xiaohang-runner:local",
            str(tmp_path / "runner"),
        ]
        assert calls[0][1]["timeout"] == 900


def test_subprocess_timeout_and_cancel_reap_only_their_own_process(tmp_path):
    async def check():
        code, out = await command([sys.executable, "-c", "print('ok')"])
        assert code == 0 and out.strip() == "ok"
        with pytest.raises(ConsoleError, match="超时"):
            await command([sys.executable, "-c", "import time; time.sleep(20)"], timeout=0.1)
        task = asyncio.create_task(command([sys.executable, "-c", "import time; time.sleep(20)"]))
        await asyncio.sleep(0.15)
        task.cancel()
        with pytest.raises(asyncio.CancelledError):
            await task

    asyncio.run(check())


def test_job_rejects_overlap_and_cancel_releases_service(tmp_path):
    runtime = Runtime(tmp_path)

    async def check():
        async def long_job():
            await asyncio.sleep(20)

        runtime.start_job("long", long_job)
        await asyncio.sleep(0)
        with pytest.raises(ConsoleError):
            runtime.start_job("overlap", long_job)
        await runtime.cancel_job()
        assert runtime.job["status"] == "failed"
        assert runtime.job_task.done()

    asyncio.run(check())


def test_cancel_stops_api_even_if_job_finished_before_click(tmp_path):
    runtime = Runtime(tmp_path)

    async def check():
        async def completed():
            return {"message": "finished"}

        runtime.start_job("quick", completed)
        await runtime.job_task
        with patch.object(runtime, "stop", new_callable=AsyncMock) as stop:
            await runtime.cancel_job()
            stop.assert_awaited_once()

    asyncio.run(check())


def test_rejected_execution_is_recorded_without_code_or_input():
    with TestClient(create_app(settings(), control_token="local-control")) as client:
        response = client.post(
            "/v1/execute",
            headers=AUTH,
            json={"language": "Python", "code": "private-code", "stdin": "private-input"},
        )
        assert response.status_code == 503
        state = client.get("/_local/state", headers={"X-Local-Control": "local-control"})
        assert state.json()["events"][0]["error_code"] == "runner_disabled"
        assert state.json()["events"][0]["role"] == "execute"
        assert "private-code" not in state.text and "private-input" not in state.text


def unused_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def test_real_owned_service_start_restart_stop_and_safe_default(tmp_path):
    # Launch actual CLI on loopback. Mock config cannot make external model calls.
    runtime = Runtime(ROOT, unused_port())
    runtime.store = ConfigStore(tmp_path)
    runtime.directory = tmp_path / ".console"
    runtime.store.save({})

    async def check():
        try:
            await runtime.start()
            original = runtime.process
            state = await runtime.state()
            assert state["ready"] and not state["needs_restart"]
            assert not state["api"]["capabilities"]["cloud_configured"]
            with pytest.raises(ConsoleError, match="DeepSeek"):
                await runtime.model_test("cloud")
            assert runtime.last_checks["cloud"]["ok"] is False
            runtime.store.save({"max_requests": 13})
            assert (await runtime.state())["needs_restart"]
            with pytest.raises(ConsoleError, match="重启"):
                runtime.require_api()
            await runtime.restart()
            assert original.poll() is not None
            assert (await runtime.state())["api"]["max_requests"] == 13

            # Continuous UI polling must not cause a false "occupied port" on restart.
            async def poll():
                while True:
                    await runtime.state()
                    await asyncio.sleep(0.02)

            polling = asyncio.create_task(poll())
            try:
                for _ in range(3):
                    await runtime.restart()
                    assert (await runtime.state())["ready"]
            finally:
                polling.cancel()
                await asyncio.gather(polling, return_exceptions=True)
            runtime.job_task = asyncio.create_task(asyncio.sleep(0))
            await runtime.job_task
            await runtime.cancel_job()
            assert not runtime.alive()
            await runtime.start()
            # Even an out-of-band corrupted .env must not block stopping our process.
            runtime.store.path.write_text("XH_MAX_REQUESTS=broken", encoding="utf-8")
            await runtime.stop()
            assert not runtime.alive()
            with socket.socket() as probe:
                probe.settimeout(0.5)
                assert probe.connect_ex(("127.0.0.1", runtime.port)) != 0
        finally:
            await runtime.close()

    asyncio.run(check())


def test_occupied_api_port_never_kills_external_listener(tmp_path):
    with socket.socket() as external:
        external.bind(("127.0.0.1", 0))
        external.listen()
        runtime = Runtime(tmp_path, external.getsockname()[1])
        with pytest.raises(ConsoleError, match="占用"):
            asyncio.run(runtime.start())
        assert runtime.process is None
        with socket.create_connection(external.getsockname(), timeout=1):
            pass
