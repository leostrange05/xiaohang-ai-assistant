"""Device authorization, administrator routing and real TLS, without paid model calls."""

import asyncio
import json
from concurrent.futures import ThreadPoolExecutor
from unittest.mock import AsyncMock, patch
from xml.etree import ElementTree

import httpx
import pytest
from fastapi.testclient import TestClient
from test_access_bridge import FixtureProvider, course_service, payload, settings
from test_console import ADMIN, ORIGIN, ROOT, unused_port

from xiaohang_console.app import create_console
from xiaohang_console.config_store import ConfigStore, ConsoleError
from xiaohang_console.runtime import Runtime
from xiaohang_console.tls import LocalIdentity
from xiaohang_service.app import create_app
from xiaohang_service.devices import DeviceStore
from xiaohang_service.errors import ServiceError


def bind(store, profile="cloud", quota=100, **kwargs):
    code = store.issue(profile, quota)["code"]
    return store.pair(code, "测试手机", **kwargs)


def auth(binding):
    return {"Authorization": "Bearer " + binding["device_token"]}


@pytest.fixture
def device_service(tmp_path):
    store = DeviceStore(tmp_path / "devices.db")
    cloud, review = FixtureProvider("deepseek-fixture"), FixtureProvider("qwen4b-fixture")
    app = create_app(
        settings(), cloud, review, device_db=store.path, control_token="private-control"
    )
    with TestClient(app, base_url="https://testserver") as client:
        yield client, store, cloud, review


def test_one_use_code_is_atomic_and_tokens_are_only_stored_as_hashes(tmp_path):
    store = DeviceStore(tmp_path / "devices.db")
    pending = store.issue()

    def consume(_):
        try:
            return store.pair(pending["code"], "phone")
        except ServiceError as e:
            return e.code

    with ThreadPoolExecutor(8) as pool:
        results = list(pool.map(consume, range(8)))
    successes = [r for r in results if isinstance(r, dict)]
    assert len(successes) == 1
    assert results.count("pairing_invalid") == 7
    assert len(store.list()) == 1
    with store.connection() as db:
        stored = str([tuple(r) for r in db.execute("SELECT * FROM devices")])
    assert successes[0]["device_token"] not in stored
    assert pending["code"] not in stored
    assert "token" not in json.dumps(store.list())


def test_expiry_regeneration_and_cancel_invalidate_challenges(tmp_path):
    store = DeviceStore(tmp_path / "devices.db")
    old = store.issue()["code"]
    fresh = store.issue()["code"]
    with pytest.raises(ServiceError):
        store.pair(old, "phone")
    store.cancel_pairing()
    with pytest.raises(ServiceError):
        store.pair(fresh, "phone")
    expired = store.issue(ttl=-1)["code"]
    assert not store.pairing_active()
    with pytest.raises(ServiceError):
        store.pair(expired, "phone")


def test_rescan_same_computer_rotates_credentials_preserves_policy_and_usage(tmp_path):
    store = DeviceStore(tmp_path / "devices.db")
    first = bind(store, "hybrid", 50)
    store.reserve(first["device_token"], 1)
    second = bind(store, "cloud", 100, existing_token=first["device_token"])
    assert second["device"]["id"] == first["device"]["id"]
    assert second["device"]["profile"] == "hybrid"
    assert second["device"]["used"] == 1 and second["device"]["quota"] == 50
    assert len(store.list()) == 1
    with pytest.raises(ServiceError):
        store.authenticate(first["device_token"])
    assert (
        DeviceStore(store.path).authenticate(second["device_token"])["id"] == first["device"]["id"]
    )


def test_quota_is_atomic_persistent_and_reset_is_explicit(tmp_path):
    store = DeviceStore(tmp_path / "devices.db")
    binding = bind(store, quota=3)

    def request(_):
        try:
            store.reserve(binding["device_token"], 1)
            return True
        except ServiceError:
            return False

    with ThreadPoolExecutor(8) as pool:
        assert sum(pool.map(request, range(10))) == 3
    restarted = DeviceStore(store.path)
    assert restarted.list()[0]["used"] == 3
    restarted.update(binding["device"]["id"], {"reset_usage": True})
    restarted.reserve(binding["device_token"], 1)
    assert restarted.list()[0]["used"] == 1


def test_https_only_pairing_and_grant_metadata(device_service):
    client, store, *_ = device_service
    code = store.issue()["code"]
    body = {"code": code, "name": "Android"}
    assert client.post("http://testserver/v1/pair", json=body).status_code == 403
    result = client.post("/v1/pair", json=body)
    assert result.status_code == 200
    binding = result.json()
    assert client.get("http://testserver/v1/device", headers=auth(binding)).status_code == 403
    assert client.post("/v1/pair", json=body).status_code == 401
    meta = client.get("/v1/device", headers=auth(binding)).json()
    assert meta["device"]["profile"] == "cloud" and "token" not in json.dumps(meta)
    caps = client.get("/v1/capabilities", headers=auth(binding)).json()
    assert caps["assigned_profile"] == "cloud" and caps["policy_version"] == 1


@pytest.mark.parametrize(
    "assigned,forged,role,expected",
    [
        ("cloud", "hybrid", "reviewer", "deepseek"),
        ("hybrid", "cloud", "reviewer", "finetuned_4b"),
        ("hybrid", "managed", "analyst", "deepseek"),
        ("hybrid", "managed", "generator", "deepseek"),
        ("hybrid", "managed", "reviser", "deepseek"),
        ("hybrid", "managed", "debugger", "deepseek"),
    ],
)
def test_phone_cannot_choose_profile_and_4b_only_reviews(
    device_service, assigned, forged, role, expected
):
    client, store, *_ = device_service
    binding = bind(store, assigned)
    body = {**payload(role=role), "profile": forged, "policy_version": 1}
    response = client.post("/v1/agent", json=body, headers=auth(binding))
    assert response.status_code == 200, response.text
    result = response.json()
    assert result["profile"] == assigned and result["provider"] == expected
    assert result["device_id"] == binding["device"]["id"] and result["policy_version"] == 1
    assert store.list()[0]["used"] == 1
    event = client.get("/_local/state", headers={"X-Local-Control": "private-control"}).json()[
        "events"
    ][0]
    assert event["device_id"] == binding["device"]["id"] and event["device_name"] == "测试手机"
    assert binding["device_token"] not in json.dumps(event)


def test_route_change_stops_old_workflow_and_new_workflow_uses_new_assignment(device_service):
    client, store, *_ = device_service
    binding = bind(store)
    body = {**payload(role="reviewer"), "profile": "managed", "policy_version": 1}
    assert (
        client.post("/v1/agent", json=body, headers=auth(binding)).json()["provider"] == "deepseek"
    )
    store.update(binding["device"]["id"], {"profile": "hybrid"})
    assert client.post("/v1/agent", json=body, headers=auth(binding)).status_code == 409
    assert store.list()[0]["used"] == 1
    body["policy_version"] = 2
    assert (
        client.post("/v1/agent", json=body, headers=auth(binding)).json()["provider"]
        == "finetuned_4b"
    )
    del body["policy_version"]
    assert client.post("/v1/agent", json=body, headers=auth(binding)).status_code == 409


def test_pausing_revoking_and_legacy_endpoints_cannot_bypass_device_policy(device_service):
    client, store, *_ = device_service
    binding = bind(store)
    for path in ("/v1/generate", "/v1/debug"):
        assert client.post(path, json={}, headers=auth(binding)).status_code == 403
    assert client.get("/_local/state", headers=auth(binding)).status_code == 404
    store.update(binding["device"]["id"], {"enabled": False})
    assert client.get("/v1/device", headers=auth(binding)).status_code == 403
    store.update(binding["device"]["id"], {"enabled": True})
    assert client.get("/v1/device", headers=auth(binding)).status_code == 200
    store.revoke(binding["device"]["id"])
    assert client.get("/v1/device", headers=auth(binding)).status_code == 401


def test_unavailable_assigned_model_fails_without_fallback_or_charging(tmp_path):
    store = DeviceStore(tmp_path / "devices.db")
    binding = bind(store, "hybrid")
    config = settings(review_api_base_url="", review_model_name="")
    provider = FixtureProvider("deepseek-fixture")
    with TestClient(
        create_app(config, provider, device_db=store.path), base_url="https://testserver"
    ) as client:
        result = client.post(
            "/v1/agent",
            headers=auth(binding),
            json={**payload(), "profile": "managed", "policy_version": 1},
        )
        assert result.status_code == 503 and store.list()[0]["used"] == 0
        assert len(provider.calls) == 0


def test_api_device_quota_stops_before_another_model_call(device_service):
    client, store, cloud, _ = device_service
    binding = bind(store, quota=1)
    body = {**payload(), "profile": "managed", "policy_version": 1}
    assert client.post("/v1/agent", json=body, headers=auth(binding)).status_code == 200
    response = client.post("/v1/agent", json=body, headers=auth(binding))
    assert response.status_code == 429
    assert response.json()["error"]["code"] == "device_quota_exceeded"
    assert len(cloud.calls) == 1 and store.list()[0]["used"] == 1


def test_execution_shares_device_quota_and_does_not_forward_policy_to_executor(tmp_path):
    store = DeviceStore(tmp_path / "devices.db")
    binding = bind(store, quota=1)
    app = create_app(settings(runner_enabled=True), FixtureProvider("test"), device_db=store.path)
    body = {"language": "Python", "code": "print(1)", "stdin": "", "policy_version": 1}
    result = {"success": True, "status": "finished", "exit_code": 0}
    with (
        TestClient(app, base_url="https://testserver") as client,
        patch.object(course_service, "run_code", return_value=result) as executor,
    ):
        assert client.post("/v1/execute", json=body, headers=auth(binding)).status_code == 200
        assert client.post("/v1/execute", json=body, headers=auth(binding)).status_code == 429
        executor.assert_called_once_with({k: v for k, v in body.items() if k != "policy_version"})


def test_console_authorization_changes_are_immediate_and_do_not_expose_tokens(tmp_path):
    runtime = Runtime(tmp_path)
    binding = bind(runtime.grants)
    with TestClient(
        create_console(runtime, "console-test-token", testing=True), base_url=ORIGIN
    ) as client:
        path = "/api/grants/" + binding["device"]["id"]
        assert client.patch(path, json={"enabled": False}).status_code == 401
        assert client.patch(path, json={"profile": "hybrid"}, headers=ADMIN).status_code == 400
        assert (
            client.patch(path, json={"quota": 9, "name": "同学的手机"}, headers=ADMIN).status_code
            == 200
        )
        state = client.get("/api/state", headers=ADMIN)
        assert state.json()["paired_devices"][0]["quota"] == 9
        assert binding["device_token"] not in state.text
        assert client.request("DELETE", path, headers=ADMIN, json={}).status_code == 200
        assert runtime.grants.list() == []


def test_qr_contains_single_use_grant_and_computer_identity_not_master_key(tmp_path):
    runtime = Runtime(tmp_path)
    runtime.store.save({})
    old_token = runtime.store.load().service_token.get_secret_value()
    with (
        patch.object(runtime, "start", new_callable=AsyncMock),
        patch.object(runtime, "phone_addresses", return_value=["https://192.168.43.2:8765"]),
    ):
        result = asyncio.run(runtime.new_pairing({"host": "192.168.43.2"}))
        value = json.loads(result["payload"])
        assert value["type"] == "xiaohang-pair" and value["version"] == 1
        assert value["certificate_sha256"] == runtime.identity.fingerprint()
        assert ElementTree.fromstring(result["svg"]).tag.endswith("svg")
        assert "path" in result["svg"]
        new_token = runtime.store.load().service_token.get_secret_value()
        assert (
            new_token != old_token
            and new_token not in json.dumps(result)
            and old_token not in json.dumps(result)
        )
        assert runtime.pairing_enabled() and runtime.network_access()
        with pytest.raises(ConsoleError):
            asyncio.run(runtime.new_pairing({"host": "evil.example"}))
        runtime.grants.pair(value["code"], "phone")
        asyncio.run(runtime.new_pairing({"host": "192.168.43.2"}))
        assert runtime.store.load().service_token.get_secret_value() == new_token


def test_identity_is_stable_and_partial_files_are_not_silently_replaced(tmp_path):
    identity = LocalIdentity(tmp_path)
    identity.ensure()
    fingerprint = identity.fingerprint()
    identity.ensure()
    assert identity.fingerprint() == fingerprint
    identity.key.unlink()
    with pytest.raises(ValueError):
        identity.ensure()


def test_local_only_status_does_not_block_api_polling_with_network_resolution(tmp_path):
    runtime = Runtime(tmp_path)
    with patch.object(runtime, "phone_addresses", side_effect=AssertionError("blocking lookup")):
        assert asyncio.run(runtime.state())["phone_addresses"] == []


def test_real_http_to_tls_transition_pairs_and_preserves_grants_across_restart(tmp_path):
    runtime = Runtime(ROOT, unused_port())
    runtime.store = ConfigStore(tmp_path)
    runtime.directory = tmp_path / ".console"
    runtime.store.save({})

    async def check():
        try:
            await runtime.start()
            assert runtime.base.startswith("http:")
            with patch.object(
                runtime, "phone_addresses", return_value=[f"https://127.0.0.1:{runtime.port}"]
            ):
                qr = json.loads((await runtime.new_pairing({"host": "127.0.0.1"}))["payload"])
            assert runtime.base.startswith("https:")
            assert (await runtime.state())["ready"]
            async with httpx.AsyncClient(
                verify=runtime.identity.context(), trust_env=False
            ) as client:
                response = await client.post(
                    runtime.base + "/v1/pair", json={"code": qr["code"], "name": "TLS phone"}
                )
                assert response.status_code == 200, response.text
                binding = response.json()
                await runtime.restart()
                result = await client.get(runtime.base + "/v1/device", headers=auth(binding))
                assert result.status_code == 200
                assert result.json()["device"]["id"] == binding["device"]["id"]
                assert (
                    await client.get(
                        runtime.base + "/v1/device", headers={"Authorization": "Bearer invalid"}
                    )
                ).status_code == 401
        finally:
            await runtime.close()

    asyncio.run(check())
