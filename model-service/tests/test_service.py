import json
import os
import threading
import unittest
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import patch

import app


class FakeModel(BaseHTTPRequestHandler):
    failed_once = False
    def log_message(self, *args):
        pass

    def do_POST(self):
        data = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        system = data["messages"][0]["content"]
        context = json.loads(data["messages"][1]["content"])
        previous = context.get("previous_stages", {})
        if "需求分析角色" in system:
            result = {"goal": "处理空输入", "inputs_outputs": "输入数字并输出结果", "constraints": [], "open_questions": []}
        elif "代码生成角色" in system:
            assert "analyst" in previous
            code = '#include <stdio.h>\nint main(void){puts("ok");return 0;}' if context.get("language") == "C" else "print('ok')"
            result = {"code": code, "explanation": "输出结果", "key_points": [], "assumptions": []}
            if os.environ.get("XH_FAKE_FAIL_ONCE") == "1" and not type(self).failed_once:
                type(self).failed_once = True
                result["code"] = "TODO"
        elif "代码审查角色" in system:
            assert "generator" in previous
            result = {"issues": []}
        elif "代码修改角色" in system:
            assert "reviewer" in previous
            result = {"code": previous["generator"]["code"], "changes": ["没有需要修改的问题"]}
        else:
            assert context.get("feedback") and context.get("current_code")
            if context["feedback"] == "second":
                assert context.get("constraints") and len(context.get("debug_history", [])) == 1
            if context["feedback"] == "afterclear":
                assert not context.get("constraints") and not previous and not context.get("debug_history")
            result = {"evidence": [context["feedback"]], "possible_causes": ["需检查输入"], "suggestions": ["检查边界"], "verification_steps": ["重试测试"], "needs_more_info": False}
        raw = json.dumps({"choices": [{"message": {"content": json.dumps(result, ensure_ascii=False)}, "finish_reason": "stop"}]}).encode()
        self.send_response(200); self.send_header("Content-Length", str(len(raw))); self.end_headers(); self.wfile.write(raw)


class ModelTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.fake = ThreadingHTTPServer(("127.0.0.1", 0), FakeModel)
        threading.Thread(target=cls.fake.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.fake.shutdown(); cls.fake.server_close()

    def test_real_http_protocol_passes_prior_results(self):
        env = {"XH_MODEL_URL": f"http://127.0.0.1:{self.fake.server_port}/chat", "XH_MODEL_NAME": "fixture", "XH_MODEL_API_KEY": "fixture", "XH_ALLOW_LOCAL_MODEL_HTTP": "1"}
        previous = {}
        with patch.dict(os.environ, env, clear=False):
            for role in ("analyst", "generator", "reviewer", "reviser"):
                result = app.call_model({"role": role, "language": "Python", "context": json.dumps({"previous_stages": previous})})
                previous[role] = json.loads(result["content"])
                self.assertEqual(previous[role]["role"], role)
            debug = app.call_model({"role": "debugger", "language": "Python", "context": json.dumps({"previous_stages": previous, "current_code": "print(1)", "feedback": "错误"})})
            self.assertEqual(json.loads(debug["content"])["evidence"], ["错误"])

    def test_incomplete_and_truncated_are_rejected(self):
        with self.assertRaises(app.ServiceError): app.validate_result("generator", '{"code":"TODO"}', "stop")
        with self.assertRaises(app.ServiceError): app.validate_result("generator", '{"code":"x","explanation":"x","key_points":[],"assumptions":[]}', "length")
        with self.assertRaises(app.ServiceError): app.validate_result("reviewer", '{"issues":"none"}', "stop")

    def test_insecure_remote_model_url_rejected(self):
        with patch.dict(os.environ, {"XH_MODEL_URL": "http://example.com/chat"}):
            with self.assertRaises(app.ServiceError): app.model_url()
        with self.assertRaises(app.ServiceError): app.call_model({"role": {}, "language": "C", "context": "x"})

    def test_model_call_quota(self):
        env = {"XH_MODEL_URL": f"http://127.0.0.1:{self.fake.server_port}/chat", "XH_MODEL_NAME": "fixture", "XH_MODEL_API_KEY": "fixture", "XH_ALLOW_LOCAL_MODEL_HTTP": "1", "XH_MAX_MODEL_CALLS": "1"}
        body = {"role": "analyst", "language": "Python", "context": json.dumps({"previous_stages": {}})}
        with patch.dict(os.environ, env, clear=False), patch.object(app, "_model_calls", 0):
            self.assertTrue(app.call_model(body)["success"])
            with self.assertRaises(app.ServiceError) as error: app.call_model(body)
            self.assertEqual(error.exception.status, 429)


class SandboxTests(unittest.TestCase):
    def test_invalid_code_rejected_without_docker(self):
        with self.assertRaises(app.ExecutionError): app.run_code({"language": "Java", "code": "x"})
        with self.assertRaises(app.ExecutionError): app.run_code({"language": [], "code": "x"})
        with self.assertRaises(app.ExecutionError): app.run_code({"language": "Python", "code": "x" * 20000})

    def test_execution_requires_service_token(self):
        server = ThreadingHTTPServer(("127.0.0.1", 0), app.Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True); thread.start()
        try:
            with patch.dict(os.environ, {"XH_SERVICE_TOKEN": ""}):
                req = urllib.request.Request(f"http://127.0.0.1:{server.server_port}/v1/execute", data=b'{}', method="POST")
                with self.assertRaises(urllib.error.HTTPError) as error:
                    urllib.request.urlopen(req)
                self.assertEqual(error.exception.code, 503)
            with patch.dict(os.environ, {"XH_SERVICE_TOKEN": "test-token"}):
                req = urllib.request.Request(f"http://127.0.0.1:{server.server_port}/v1/execute", data=b'{}', method="POST")
                with self.assertRaises(urllib.error.HTTPError) as error:
                    urllib.request.urlopen(req)
                self.assertEqual(error.exception.code, 401)
        finally:
            server.shutdown(); server.server_close(); thread.join()

    @unittest.skipUnless(os.environ.get("XH_RUN_DOCKER_TESTS") == "1", "requires Docker and xiaohang-runner:local")
    def test_execution_works_without_model_configuration(self):
        server = ThreadingHTTPServer(("127.0.0.1", 0), app.Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True); thread.start()
        try:
            with patch.dict(os.environ, {"XH_SERVICE_TOKEN": "test-token", "XH_MODEL_URL": "", "XH_MODEL_NAME": "", "XH_MODEL_API_KEY": ""}):
                headers = {"Authorization": "Bearer test-token", "Content-Type": "application/json"}
                payload = json.dumps({"language": "Python", "code": "print(42)", "stdin": ""}).encode()
                req = urllib.request.Request(f"http://127.0.0.1:{server.server_port}/v1/execute", data=payload, headers=headers, method="POST")
                with urllib.request.urlopen(req, timeout=20) as response:
                    result = json.load(response)
                self.assertEqual(result["exit_code"], 0)
                self.assertIn("42", result["stdout"])
                payload = json.dumps({"role": "analyst", "language": "Python", "context": "test"}).encode()
                req = urllib.request.Request(f"http://127.0.0.1:{server.server_port}/v1/agent", data=payload, headers=headers, method="POST")
                with self.assertRaises(urllib.error.HTTPError) as error: urllib.request.urlopen(req)
                self.assertEqual(error.exception.code, 503)
        finally:
            server.shutdown(); server.server_close(); thread.join()

    @unittest.skipUnless(os.environ.get("XH_RUN_DOCKER_TESTS") == "1", "requires Docker and xiaohang-runner:local")
    def test_container_execution_and_limits(self):
        cases = [
            ({"language": "Python", "code": "print(input())", "stdin": "hello\n"}, "finished", 0, "hello"),
            ({"language": "C", "code": '#include <stdio.h>\nint main(void){puts("ok");return 0;}'}, "finished", 0, "ok"),
            ({"language": "C", "code": "int main( {"}, "finished", 1, ""),
        ]
        for payload, status, code, output in cases:
            with self.subTest(payload=payload):
                result = app.run_code(payload)
                self.assertEqual(result["status"], status)
                self.assertEqual(result["exit_code"], code)
                self.assertIn(output, result["stdout"])
                self.assertEqual(result["limits"]["network"], "none")
        timed = app.run_code({"language": "Python", "code": "while True: pass"})
        self.assertEqual(timed["status"], "timeout")
        noisy = app.run_code({"language": "Python", "code": "while True: print('x'*1000, flush=True)"})
        self.assertEqual(noisy["status"], "output_limit")
        blocked = app.run_code({"language": "Python", "code": "import socket\ns=socket.socket();s.settimeout(2)\ns.connect(('1.1.1.1',80))"})
        self.assertEqual(blocked["status"], "finished")
        self.assertNotEqual(blocked["exit_code"], 0)
        self.assertIn("Network is unreachable", blocked["stderr"])
        readonly = app.run_code({"language": "Python", "code": "open('/runner/probe', 'w').write('x')"})
        self.assertEqual(readonly["status"], "finished")
        self.assertNotEqual(readonly["exit_code"], 0)


if __name__ == "__main__": unittest.main()
