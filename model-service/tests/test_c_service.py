import asyncio
import json
import os
from contextlib import contextmanager

import httpx
import pytest
from fastapi.testclient import TestClient
from pydantic import ValidationError

from xiaohang_service.app import create_app
from xiaohang_service.config import Settings
from xiaohang_service.errors import ServiceError
from xiaohang_service.providers import Completion, OpenAICompatibleProvider
from xiaohang_service.schemas import GenerateRequest
from xiaohang_service.service import ModelService

STAGE = {
    "role": "generator",
    "language": "Python",
    "instruction": "按前一阶段的分析生成代码。",
    "context": "输入为整数列表，输出最大值。",
    "constraints": ["不使用第三方库"],
}
DEBUG = {
    "language": "Python",
    "code": "values = [1]\nprint(values[1])",
    "error_message": "IndexError: list index out of range",
}
FEEDBACK = {
    "diagnosis": "代码访问了不存在的列表元素。",
    "evidence": ["列表只有一个元素，合法下标为 0，代码却访问下标 1。"],
    "suggestions": ["如果需要第一个元素，将下标改为 0。"],
    "verification_steps": ["用单元素列表验证输出，并另测空列表。"],
    "suggested_code": "values = [1]\nprint(values[0])",
}


@pytest.fixture(autouse=True)
def isolate_environment(monkeypatch):
    for name in list(os.environ):
        if name.startswith("XH_"):
            monkeypatch.delenv(name)

    async def forbid_network(*args, **kwargs):
        raise AssertionError("Unit tests must not contact real network endpoints")

    monkeypatch.setattr(httpx.AsyncHTTPTransport, "handle_async_request", forbid_network)


@pytest.fixture
def client():
    with TestClient(create_app(Settings(_env_file=None))) as test_client:
        yield test_client


def upstream_body(content="有效代码和解释", finish_reason="stop"):
    return {
        "choices": [{"message": {"content": content}, "finish_reason": finish_reason}],
        "usage": {"prompt_tokens": 100, "completion_tokens": 20, "total_tokens": 120},
    }


@contextmanager
def upstream_client(handler, **overrides):
    values = {
        "provider": "openai_compatible",
        "api_base_url": "https://model.example/v1",
        "model_name": "test-model",
        "api_key": "upstream-secret",
    }
    values.update(overrides)
    settings = Settings(_env_file=None, **values)
    transport = httpx.MockTransport(handler)
    http_client = httpx.AsyncClient(transport=transport, trust_env=False)
    try:
        provider = OpenAICompatibleProvider(settings, http_client)
        with TestClient(create_app(settings, provider)) as test_client:
            yield test_client
    finally:
        asyncio.run(http_client.aclose())


def test_health_and_api_schema_are_available_without_a_model(client):
    assert client.get("/health").json()["provider"] == "mock"
    paths = client.get("/openapi.json").json()["paths"]
    assert {"/health", "/v1/generate", "/v1/debug"} <= set(paths)


@pytest.mark.parametrize("role", ["analyst", "generator", "reviewer", "reviser", "debugger"])
def test_mock_stage_is_explicitly_simulated(client, role):
    response = client.post("/v1/generate", json={**STAGE, "role": role})
    assert response.status_code == 200
    body = response.json()
    assert body["success"] is True
    assert body["source"] == "mock"
    assert "[模拟]" in body["content"]
    assert body["role"] == role
    assert body["code_executed"] is False
    assert body["usage"] is None
    assert response.headers["x-request-id"] == body["request_id"]


def test_mock_debug_does_not_claim_to_have_diagnosed_the_code(client):
    response = client.post("/v1/debug", json=DEBUG)
    assert response.status_code == 200
    body = response.json()
    assert body["source"] == "mock"
    assert body["feedback"]["suggested_code"] is None
    assert "[模拟]" in body["feedback"]["diagnosis"]
    assert body["code_executed"] is False


@pytest.mark.parametrize(
    "patch",
    [
        {"instruction": "   "},
        {"context": "x" * 24001},
        {"role": "administrator"},
        {"max_tokens": 100000},
        {"constraints": ["   "]},
        {"api_base_url": "https://untrusted.example"},
    ],
)
def test_bad_stage_requests_are_rejected_without_echoing_input(client, patch):
    response = client.post("/v1/generate", json={**STAGE, **patch})
    assert response.status_code == 422
    assert response.json()["error"]["code"] == "invalid_request"
    assert "untrusted.example" not in response.text


def test_debug_requires_error_or_test_evidence(client):
    response = client.post("/v1/debug", json={"language": "Python", "code": "print(1)"})
    assert response.status_code == 422


@pytest.mark.parametrize(
    "patch", [{"code": " \n "}, {"error_message": " \n ", "test_output": "\t"}]
)
def test_debug_rejects_blank_code_and_evidence(client, patch):
    assert client.post("/v1/debug", json={**DEBUG, **patch}).status_code == 422


def test_code_indentation_and_error_whitespace_are_preserved():
    request_body = {
        **DEBUG,
        "code": "    print(1)\n",
        "error_message": "  File <stdin>, line 1\n    print(1)\nIndentationError\n",
    }
    feedback = {**FEEDBACK, "suggested_code": "print(1)\n"}

    def handler(request):
        body = json.loads(request.content)
        evidence = json.loads(body["messages"][1]["content"])
        assert evidence["code"] == request_body["code"]
        assert evidence["error_message"] == request_body["error_message"]
        return httpx.Response(200, json=upstream_body(json.dumps(feedback)))

    with upstream_client(handler) as client:
        response = client.post("/v1/debug", json=request_body)
    assert response.status_code == 200
    assert response.json()["feedback"]["suggested_code"] == "print(1)\n"


def test_service_token_is_separate_from_model_credentials():
    with TestClient(create_app(Settings(_env_file=None, service_token="team-token"))) as client:
        assert client.post("/v1/generate", json=STAGE).status_code == 401
        assert (
            client.post(
                "/v1/generate", json=STAGE, headers={"Authorization": "Bearer wrong"}
            ).status_code
            == 401
        )
        assert (
            client.post(
                "/v1/generate", json=STAGE, headers={"Authorization": "Bearer team-token"}
            ).status_code
            == 200
        )


def test_request_budget_is_enforced_without_automatic_reset():
    with TestClient(create_app(Settings(_env_file=None, max_requests=1))) as client:
        assert client.post("/v1/generate", json=STAGE).status_code == 200
        response = client.post("/v1/generate", json=STAGE)
        assert response.status_code == 429
        assert response.json()["error"]["code"] == "request_budget_exhausted"


def test_upstream_receives_context_and_constraints_with_server_token_cap():
    captured = []

    def handler(request):
        captured.append(json.loads(request.content))
        assert str(request.url) == "https://model.example/v1/chat/completions"
        assert request.headers["authorization"] == "Bearer upstream-secret"
        return httpx.Response(200, json=upstream_body())

    with upstream_client(handler, max_output_tokens=128) as client:
        response = client.post("/v1/generate", json={**STAGE, "max_tokens": 2048})
    assert response.status_code == 200
    assert response.json()["source"] == "model"
    assert response.json()["usage"]["total_tokens"] == 120
    assert captured[0]["max_tokens"] == 128
    message = json.loads(captured[0]["messages"][1]["content"])
    assert message["context"] == STAGE["context"]
    assert message["constraints"] == STAGE["constraints"]
    assert "upstream-secret" not in response.text


@pytest.mark.parametrize(
    "status,expected_status,code,retryable",
    [
        (401, 502, "upstream_auth_failed", False),
        (403, 502, "upstream_auth_failed", False),
        (402, 502, "upstream_quota_exhausted", False),
        (429, 503, "upstream_rate_limited", True),
        (408, 504, "upstream_timeout", True),
        (500, 502, "upstream_unavailable", True),
        (400, 502, "upstream_request_rejected", False),
        (302, 502, "upstream_request_rejected", False),
    ],
)
def test_upstream_failures_are_sanitized_and_never_auto_retried(
    status, expected_status, code, retryable
):
    calls = []

    def handler(request):
        calls.append(request)
        return httpx.Response(status, text="private-upstream-error-with-secret")

    with upstream_client(handler) as client:
        response = client.post("/v1/generate", json=STAGE)
    assert response.status_code == expected_status
    assert response.json()["error"]["code"] == code
    assert response.json()["error"]["retryable"] is retryable
    assert "private-upstream" not in response.text
    assert len(calls) == 1


@pytest.mark.parametrize(
    "exception,expected_status,code",
    [
        (httpx.ReadTimeout, 504, "upstream_timeout"),
        (httpx.ConnectError, 502, "upstream_unreachable"),
    ],
)
def test_network_failure_has_a_stable_error_contract(exception, expected_status, code):
    def handler(request):
        raise exception("private network details", request=request)

    with upstream_client(handler) as client:
        response = client.post("/v1/generate", json=STAGE)
    assert response.status_code == expected_status
    assert response.json()["error"]["code"] == code
    assert "private network" not in response.text


@pytest.mark.parametrize(
    "body,code",
    [
        ({"choices": []}, "invalid_upstream_response"),
        ({"unexpected": True}, "invalid_upstream_response"),
        (upstream_body(content="  "), "empty_output"),
        (upstream_body(finish_reason="length"), "incomplete_output"),
        (upstream_body(finish_reason="tool_calls"), "incomplete_output"),
        (upstream_body(finish_reason=None), "incomplete_output"),
        (upstream_body(content="", finish_reason="content_filter"), "model_refused"),
    ],
)
def test_unusable_outputs_are_not_reported_as_success(body, code):
    with upstream_client(lambda request: httpx.Response(200, json=body)) as client:
        response = client.post("/v1/generate", json=STAGE)
    assert response.status_code == 502
    assert response.json()["success"] is False
    assert response.json()["error"]["code"] == code


def test_debug_parses_json_fence_and_preserves_all_input_evidence():
    def handler(request):
        body = json.loads(request.content)
        assert body["response_format"] == {"type": "json_object"}
        payload = json.loads(body["messages"][1]["content"])
        assert payload["code"] == DEBUG["code"]
        assert payload["error_message"] == DEBUG["error_message"]
        content = "```json\n" + json.dumps(FEEDBACK, ensure_ascii=False) + "\n```"
        return httpx.Response(200, json=upstream_body(content))

    with upstream_client(handler, json_mode=True) as client:
        response = client.post("/v1/debug", json=DEBUG)
    assert response.status_code == 200
    assert response.json()["feedback"] == FEEDBACK
    assert response.json()["code_executed"] is False


@pytest.mark.parametrize("content", ["not json", "{}", '{"diagnosis": "只有结论"}'])
def test_malformed_debug_feedback_is_an_error(content):
    with upstream_client(
        lambda request: httpx.Response(200, json=upstream_body(content))
    ) as client:
        response = client.post("/v1/debug", json=DEBUG)
    assert response.status_code == 502
    assert response.json()["error"]["code"] == "invalid_debug_output"


def test_total_timeout_releases_concurrency_slot():
    class SlowProvider:
        async def complete(self, *args, **kwargs):
            await asyncio.sleep(10)

    with TestClient(
        create_app(Settings(_env_file=None, request_timeout_seconds=0.01), SlowProvider())
    ) as client:
        response = client.post("/v1/generate", json=STAGE)
        assert response.status_code == 504
        assert client.app.state.service.in_flight == 0


def test_busy_request_does_not_consume_budget():
    async def scenario():
        entered, release = asyncio.Event(), asyncio.Event()

        class BlockingProvider:
            async def complete(self, *args, **kwargs):
                entered.set()
                await release.wait()
                return Completion(content="测试输出", model="test", source="model")

        service = ModelService(
            Settings(_env_file=None, max_concurrent_requests=1), BlockingProvider()
        )
        first = asyncio.create_task(service.generate(GenerateRequest(**STAGE), "first"))
        await entered.wait()
        try:
            with pytest.raises(ServiceError, match="其他请求"):
                await service.generate(GenerateRequest(**STAGE), "second")
            assert service.attempts == 1
        finally:
            release.set()
            await first
        assert service.in_flight == 0

    asyncio.run(scenario())


def test_live_mode_fails_fast_without_valid_configuration():
    with pytest.raises(ValidationError):
        Settings(_env_file=None, provider="openai_compatible")
    with pytest.raises(ValidationError):
        Settings(
            _env_file=None,
            provider="openai_compatible",
            model_name="test",
            api_base_url="https://user:secret@example.com/v1",
        )


def test_unexpected_provider_failure_does_not_expose_private_details():
    class BrokenProvider:
        async def complete(self, *args, **kwargs):
            raise RuntimeError("private-key-and-user-code")

    with TestClient(create_app(Settings(_env_file=None), BrokenProvider())) as client:
        response = client.post("/v1/generate", json=STAGE)
    assert response.status_code == 500
    assert response.json()["error"]["code"] == "internal_error"
    assert "private-key" not in response.text
    assert response.json()["request_id"] == response.headers["x-request-id"]


@pytest.mark.parametrize(
    "base_url,expected_url",
    [
        ("https://api.deepseek.com", "https://api.deepseek.com/chat/completions"),
        ("https://api.deepseek.com/", "https://api.deepseek.com/chat/completions"),
        ("https://relay.example/v1", "https://relay.example/v1/chat/completions"),
        ("https://relay.example/gateway/v1/", "https://relay.example/gateway/v1/chat/completions"),
    ],
)
def test_compatible_base_urls_preserve_provider_path_and_bearer_auth(base_url, expected_url):
    def handler(request):
        assert str(request.url) == expected_url
        assert request.headers["authorization"] == "Bearer upstream-secret"
        body = json.loads(request.content)
        assert body["model"] == "configured-model-id"
        assert body["stream"] is False
        assert "thinking" not in body
        assert "response_format" not in body
        return httpx.Response(200, json=upstream_body())

    with upstream_client(
        handler, api_base_url=base_url, model_name="configured-model-id"
    ) as client:
        response = client.post("/v1/generate", json=STAGE)
    assert response.status_code == 200
    assert response.json()["model"] == "configured-model-id"


@pytest.mark.parametrize("reported", ["actual-model-version", None, "", 7])
def test_model_attribution_uses_reported_name_or_configured_fallback(reported):
    def handler(request):
        return httpx.Response(200, json={**upstream_body(), "model": reported})

    with upstream_client(handler) as client:
        response = client.post("/v1/generate", json=STAGE)
    assert response.status_code == 200
    assert response.json()["model"] == (
        "actual-model-version" if reported == "actual-model-version" else "test-model"
    )


@pytest.mark.parametrize("mode", ["disabled", "enabled"])
def test_deepseek_thinking_is_explicit_and_only_final_answer_is_returned(mode):
    def handler(request):
        body = json.loads(request.content)
        assert body["thinking"] == {"type": mode}
        reply = upstream_body("最终审查结果")
        reply["choices"][0]["message"]["reasoning_content"] = "不是最终回答的内部字段"
        reply["usage"].update(
            prompt_cache_hit_tokens=80,
            prompt_cache_miss_tokens=20,
            completion_tokens_details={"reasoning_tokens": 5},
        )
        return httpx.Response(200, json=reply)

    with upstream_client(
        handler, api_base_url="https://api.deepseek.com", thinking_mode=mode
    ) as client:
        response = client.post("/v1/generate", json={**STAGE, "role": "reviewer"})
    assert response.status_code == 200
    assert response.json()["content"] == "最终审查结果"
    assert "内部字段" not in response.text
    assert response.json()["usage"] == {
        "prompt_tokens": 100,
        "completion_tokens": 20,
        "total_tokens": 120,
    }


@pytest.mark.parametrize("content", [None, "", "   "])
def test_deepseek_reasoning_alone_does_not_count_as_a_final_answer(content):
    body = upstream_body(content=content)
    body["choices"][0]["message"]["reasoning_content"] = "只有思考，没有最终结果"
    with upstream_client(lambda request: httpx.Response(200, json=body)) as client:
        response = client.post("/v1/generate", json=STAGE)
    assert response.status_code == 502
    assert response.json()["error"]["code"] == "empty_output"


@pytest.mark.parametrize("blank_output", [False, True])
def test_deepseek_json_mode_checks_final_debug_payload(blank_output):
    def handler(request):
        body = json.loads(request.content)
        assert body["thinking"] == {"type": "disabled"}
        assert body["response_format"] == {"type": "json_object"}
        assert "json" in body["messages"][0]["content"].lower()
        answer = "   " if blank_output else json.dumps(FEEDBACK, ensure_ascii=False)
        return httpx.Response(200, json=upstream_body(answer))

    with upstream_client(
        handler,
        api_base_url="https://api.deepseek.com",
        thinking_mode="disabled",
        json_mode=True,
    ) as client:
        response = client.post("/v1/debug", json=DEBUG)
    if blank_output:
        assert response.status_code == 502
        assert response.json()["error"]["code"] == "empty_output"
    else:
        assert response.status_code == 200
        assert response.json()["feedback"] == FEEDBACK


@pytest.mark.parametrize("suffix", ["/chat/completions", "/chat/completions/"])
def test_full_endpoint_is_rejected_as_base_url(suffix):
    with pytest.raises(ValidationError, match="基础地址"):
        Settings(
            _env_file=None,
            provider="openai_compatible",
            api_base_url="https://relay.example/v1" + suffix,
            model_name="test-model",
        )


def test_unknown_thinking_mode_is_rejected():
    with pytest.raises(ValidationError):
        Settings(_env_file=None, thinking_mode="unsupported")
