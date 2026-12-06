import json
from unittest.mock import patch

import pytest
from fastapi.testclient import TestClient

from xiaohang_service.agent_access import course_service
from xiaohang_service.app import create_app
from xiaohang_service.config import Settings
from xiaohang_service.errors import ServiceError
from xiaohang_service.providers import Completion

RESULTS = {
    "analyst": {
        "goal": "求最大值",
        "inputs_outputs": "整数列表到最大值",
        "constraints": [],
        "open_questions": [],
    },
    "generator": {
        "code": "print(1)\n",
        "explanation": "示例说明",
        "key_points": [],
        "assumptions": [],
    },
    "reviewer": {"issues": []},
    "reviser": {"code": "print(1)\n", "changes": ["保留代码"]},
    "debugger": {
        "evidence": ["用户报错"],
        "possible_causes": ["输入为空"],
        "suggestions": ["检查输入"],
        "verification_steps": ["测试空输入"],
        "needs_more_info": False,
    },
}


class FixtureProvider:
    def __init__(self, model):
        self.model = model
        self.calls = []
        self.failure = None

    async def complete(self, messages, max_tokens, temperature, *, json_output=False):
        self.calls.append(messages)
        if self.failure:
            raise self.failure
        role = next(
            role
            for role, (name, _) in course_service.ROLES.items()
            if name + "角色" in messages[0]["content"]
        )
        return Completion(json.dumps(RESULTS[role], ensure_ascii=False), self.model, "model")


def settings(**overrides):
    values = dict(
        provider="openai_compatible",
        api_base_url="https://api.deepseek.com",
        model_name="deepseek-fixture",
        api_key="test-only-key",
        service_token="team-token",
        review_api_base_url="http://127.0.0.1:18081/v1",
        review_model_name="qwen4b-fixture",
        docker_wsl_distribution="",
    )
    values.update(overrides)
    return Settings(_env_file=None, **values)


def payload(role="analyst", profile="cloud", previous=None):
    return dict(
        role=role,
        language="Python",
        instruction="完成当前阶段",
        context=json.dumps({"requirement": "求最大值", "previous_stages": previous or {}}),
        profile=profile,
    )


AUTH = {"Authorization": "Bearer team-token"}


@pytest.mark.parametrize("profile", ["cloud", "hybrid"])
def test_all_stages_preserve_schema_and_only_hybrid_reviewer_uses_4b(profile):
    cloud, review = FixtureProvider("deepseek-fixture"), FixtureProvider("qwen4b-fixture")
    with TestClient(create_app(settings(), cloud, review)) as client:
        previous = {}
        for role in RESULTS:
            response = client.post("/v1/agent", json=payload(role, profile, previous), headers=AUTH)
            assert response.status_code == 200, response.text
            data = response.json()
            use_review = profile == "hybrid" and role == "reviewer"
            assert data["model"] == ("qwen4b-fixture" if use_review else "deepseek-fixture")
            assert data["provider"] == ("finetuned_4b" if use_review else "deepseek")
            assert data["profile"] == profile and data["source"] == "model"
            assert data["code_executed"] is False
            parsed = json.loads(data["content"])
            assert parsed["role"] == role
            assert data["request_id"] == response.headers["x-request-id"]
            previous[role] = parsed
        assert len(review.calls) == (1 if profile == "hybrid" else 0)
        assert len(cloud.calls) == (4 if profile == "hybrid" else 5)
        last_context = json.loads(cloud.calls[-1][1]["content"])
        assert "reviewer" in last_context["previous_stages"]
        assert last_context["stage_instruction"] == "完成当前阶段"


def test_hybrid_missing_configuration_rejects_analyst_before_any_charge():
    cloud = FixtureProvider("deepseek-fixture")
    config = settings(review_api_base_url="", review_model_name="")
    with TestClient(create_app(config, cloud)) as client:
        caps = client.get("/v1/capabilities", headers=AUTH).json()
        assert caps["cloud_configured"] is True and caps["hybrid_configured"] is False
        response = client.post("/v1/agent", json=payload(profile="hybrid"), headers=AUTH)
        assert response.status_code == 503
        assert response.json()["error"]["code"] == "review_model_not_configured"
    assert not cloud.calls


def test_analysis_preserves_deepseek_structured_inputs_outputs(monkeypatch):
    analysis = {
        **RESULTS["analyst"],
        "inputs_outputs": {
            "inputs": ["一组整数", "元素个数"],
            "outputs": ["最大值", "空数组时提示"],
        },
    }
    monkeypatch.setitem(RESULTS, "analyst", analysis)
    with TestClient(create_app(settings(), FixtureProvider("deepseek-fixture"))) as client:
        response = client.post("/v1/agent", json=payload(), headers=AUTH)
    assert response.status_code == 200
    output = json.loads(response.json()["content"])
    assert output["inputs_outputs"] == "输入：一组整数；元素个数\n输出：最大值；空数组时提示"


@pytest.mark.parametrize(
    "io",
    [
        {},
        {"inputs": ["x"]},
        {"inputs": None, "outputs": ["y"]},
        {"inputs": [{"bad": "object"}], "outputs": ["y"]},
        {"inputs": ["x"], "outputs": ["y"], "extra": "keep this"},
    ],
)
def test_analysis_rejects_incomplete_or_invalid_io_instead_of_inventing_fields(monkeypatch, io):
    monkeypatch.setitem(RESULTS, "analyst", {**RESULTS["analyst"], "inputs_outputs": io})
    with TestClient(create_app(settings(), FixtureProvider("deepseek-fixture"))) as client:
        response = client.post("/v1/agent", json=payload(), headers=AUTH)
    assert response.status_code == 502
    assert response.json()["error"]["code"] == "invalid_stage_output"


def test_review_failure_does_not_fallback_to_deepseek():
    cloud, review = FixtureProvider("deepseek-fixture"), FixtureProvider("qwen4b-fixture")
    review.failure = ServiceError("upstream_unreachable", "4B 不可达", 502, True)
    with TestClient(create_app(settings(), cloud, review)) as client:
        response = client.post("/v1/agent", json=payload("reviewer", "hybrid"), headers=AUTH)
        assert response.status_code == 502
        assert response.json()["error"]["code"] == "upstream_unreachable"
    assert len(review.calls) == 1 and not cloud.calls


@pytest.mark.parametrize(
    "extra",
    [{"api_base_url": "https://other.example"}, {"model": "override"}, {"profile": "custom"}],
)
def test_phone_cannot_override_computer_model_or_upstream(extra):
    cloud = FixtureProvider("deepseek-fixture")
    with TestClient(create_app(settings(), cloud)) as client:
        response = client.post("/v1/agent", json={**payload(), **extra}, headers=AUTH)
        assert response.status_code == 422
    assert not cloud.calls


def test_cloud_profile_refuses_non_official_upstream():
    cloud = FixtureProvider("other")
    with TestClient(create_app(settings(api_base_url="https://relay.example/v1"), cloud)) as client:
        response = client.post("/v1/agent", json=payload(), headers=AUTH)
        assert response.status_code == 503
        assert response.json()["error"]["code"] == "cloud_not_configured"
    assert not cloud.calls


def test_capabilities_and_agent_require_service_auth_and_hide_credentials():
    with TestClient(create_app(settings(), FixtureProvider("fixture"))) as client:
        assert client.get("/v1/capabilities").status_code == 401
        assert client.post("/v1/agent", json=payload()).status_code == 401
        response = client.get("/v1/capabilities", headers=AUTH)
        assert response.status_code == 200
        assert "test-only-key" not in response.text and "team-token" not in response.text


def test_cloud_and_review_share_one_budget():
    cloud, review = FixtureProvider("deepseek-fixture"), FixtureProvider("qwen4b-fixture")
    with TestClient(create_app(settings(max_requests=1), cloud, review)) as client:
        assert client.post("/v1/agent", json=payload(), headers=AUTH).status_code == 200
        response = client.post("/v1/agent", json=payload("reviewer", "hybrid"), headers=AUTH)
        assert response.status_code == 429
    assert not review.calls


def test_sandbox_bridge_is_explicitly_enabled_and_reuses_existing_executor():
    body = {"language": "Python", "code": "print(1)", "stdin": ""}
    with TestClient(create_app(settings())) as client:
        assert client.post("/v1/execute", json=body, headers=AUTH).status_code == 503
    result = {
        "success": True,
        "status": "finished",
        "stdout": "1\n",
        "stderr": "",
        "exit_code": 0,
        "limits": {},
    }
    with patch.object(course_service, "run_code", return_value=result) as executor:
        with TestClient(create_app(settings(runner_enabled=True))) as client:
            assert client.post("/v1/execute", json=body, headers=AUTH).json() == result
        executor.assert_called_once_with(body)
