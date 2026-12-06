package edu.xiaohang.assistant.connections

import edu.xiaohang.assistant.network.ModelRequest
import edu.xiaohang.assistant.python.runPythonWithFallback
import edu.xiaohang.assistant.workflow.RealWorkflow
import edu.xiaohang.assistant.workflow.TaskInput
import edu.xiaohang.assistant.workflow.emptyStages
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

class AccessClientTest {
    private lateinit var upstream: MockWebServer
    private lateinit var computer: MockWebServer
    private lateinit var config: AccessConfig
    private val request = ModelRequest("reviewer", "Python", "审查代码",
        """{"previous_stages":{"generator":{"code":"print(1)"}}}""")

    @Before fun start() {
        upstream = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
        computer = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
        // Windows may reverse-resolve 127.0.0.1 to a Docker alias. Keep fixture URLs literal.
        config = AccessConfig(AccessMode.CUSTOM, upstream.url("/v1/").newBuilder().host("127.0.0.1").build().toString(), "my-model",
            "user-model-key", false, computer.url("/").newBuilder().host("127.0.0.1").build().toString(), "computer-token")
    }
    @After fun stop() { upstream.shutdown(); computer.shutdown() }
    private fun reply(content: String = """{"issues":[]}""", finish: String = "stop"): String =
        JSONObject().put("model", "actual-model").put("choices", JSONArray().put(JSONObject()
            .put("message", JSONObject().put("content", content)).put("finish_reason", finish))).toString()
    private fun serverReply(profile: String, provider: String, role: String = "reviewer", content: String = """{"issues":[]}"""): String =
        JSONObject().put("success", true).put("source", "model").put("profile", profile).put("provider", provider)
            .put("model", if (provider == "finetuned_4b") "qwen4b-review" else "deepseek-configured")
            .put("request_id", "server-request-id").put("code_executed", false).put("role", role)
            .put("finish_reason", "completed").put("content", content).toString()
    private fun mock(body: String, status: Int = 200) = MockResponse().setResponseCode(status).setBody(body)
    private fun failure(action: suspend () -> Unit): AccessFailure = assertThrows(AccessFailure::class.java) { runBlocking { action() } }

    @Test fun customModeCallsOnlyUserEndpointAndStoresActualSource() = runBlocking {
        upstream.enqueue(mock(reply()))
        val response = AccessClient(config).request(request)
        val sent = upstream.takeRequest()
        assertEquals("/v1/chat/completions", sent.path)
        assertEquals("Bearer user-model-key", sent.getHeader("Authorization"))
        val body = JSONObject(sent.body.readUtf8())
        assertEquals("my-model", body.getString("model"))
        assertFalse(body.has("thinking"))
        assertFalse(body.has("response_format"))
        assertFalse(body.getBoolean("stream"))
        assertEquals(0, computer.requestCount)
        val meta = JSONObject(response.content).getJSONObject("_xh_meta")
        assertEquals("custom", meta.getString("mode"))
        assertEquals("actual-model", meta.getString("model"))
        assertFalse(response.content.contains("user-model-key"))
        assertFalse(response.content.contains("computer-token"))
    }

    @Test fun compatibleJsonExtensionIsOptIn() = runBlocking {
        upstream.enqueue(mock(reply()))
        AccessClient(config.copy(compatibleJsonMode = true)).request(request)
        val body = JSONObject(upstream.takeRequest().body.readUtf8())
        assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
        assertFalse(body.has("thinking"))
    }

    @Test fun modelDiscoveryUsesProviderGetWithPathPrefixAndNoSelectedModel() = runBlocking {
        for (prefix in listOf("/", "/v1/", "/gateway/v1/")) {
            upstream.enqueue(mock("""{"object":"list","data":[{"id":"model-b","name":"Display name"},{"id":"model-a"},{"id":"model-b"}]}"""))
            val base = upstream.url(prefix).newBuilder().host("127.0.0.1").build().toString()
            val models = AccessClient(config.copy(apiBaseUrl = base, apiModel = "",
                computerBaseUrl = "", computerToken = "")).listModels()
            assertEquals(listOf("model-b", "model-a"), models)
            val sent = upstream.takeRequest()
            assertEquals("GET", sent.method)
            assertEquals(prefix + "models", sent.path)
            assertEquals("Bearer user-model-key", sent.getHeader("Authorization"))
            assertEquals(0L, sent.bodySize)
        }
        assertEquals(0, computer.requestCount)
        assertEquals("https://api.deepseek.com/models", endpoint("https://api.deepseek.com", "models", false).toString())
        assertEquals("https://api.deepseek.com/v1/models", endpoint("https://api.deepseek.com/v1", "models", false).toString())
    }

    @Test fun manualModelStillWorksWhenModelListingIsUnavailable() = runBlocking {
        upstream.enqueue(mock("private user-model-key", 404))
        val client = AccessClient(config.copy(apiModel = "manual-unlisted-model"))
        assertEquals("models_unsupported", failure { client.listModels() }.code)
        assertEquals("/v1/models", upstream.takeRequest().path)
        upstream.enqueue(mock(reply()))
        client.request(request)
        val sent = upstream.takeRequest()
        assertEquals("/v1/chat/completions", sent.path)
        assertEquals("manual-unlisted-model", JSONObject(sent.body.readUtf8()).getString("model"))
    }

    @Test fun modelDiscoveryDoesNotSelectFirstModelOrRequireItInCatalog() = runBlocking {
        upstream.enqueue(mock("""{"data":[{"id":"another-model"}]}"""))
        val client = AccessClient(config)
        assertEquals(listOf("another-model"), client.listModels())
        upstream.takeRequest()
        upstream.enqueue(mock(reply()))
        client.request(request)
        assertEquals("my-model", JSONObject(upstream.takeRequest().body.readUtf8()).getString("model"))
    }

    @Test fun modelDiscoveryValidatesConfigurationBeforeSendingCredentials() {
        assertEquals("not_configured", failure { AccessClient(config.copy(apiKey = " ")).listModels() }.code)
        assertEquals("models_mode", failure { AccessClient(config.copy(mode = AccessMode.CLOUD)).listModels() }.code)
        assertEquals("models_mode", failure { AccessClient(config.copy(mode = AccessMode.HYBRID)).listModels() }.code)
        assertEquals("invalid_token", failure { AccessClient(config.copy(apiKey = "bad\nkey")).listModels() }.code)
        for (base in listOf("http://remote.example/v1", "https://user:key@example.org/v1",
            "https://example.org/v1?key=secret", config.apiBaseUrl + "models")) {
            assertThrows(java.io.IOException::class.java) { runBlocking { AccessClient(config.copy(apiBaseUrl = base)).listModels() } }
        }
        assertEquals(0, upstream.requestCount); assertEquals(0, computer.requestCount)
    }

    @Test fun emptyModelCatalogIsValidButMalformedCatalogIsRejected() = runBlocking {
        upstream.enqueue(mock("""{"data":[]}"""))
        assertTrue(AccessClient(config).listModels().isEmpty())
        for (body in listOf("{}", """{"data":{}}""", """{"data":[{},null,7,{"id":" "},{"id":null},{"id":"bad\nmodel"}]}""")) {
            upstream.enqueue(mock(body))
            assertEquals("invalid_model_list", failure { AccessClient(config).listModels() }.code)
        }
        upstream.enqueue(mock("not-json"))
        assertEquals("invalid_response", failure { AccessClient(config).listModels() }.code)
    }

    @Test fun modelCatalogIgnoresBrokenEntriesAndExtraProviderMetadata() = runBlocking {
        upstream.enqueue(mock("""{"object":"list","data":[null,7,{"id":4},{"id":""},{"id":" valid-id ","context_window":32000},{"id":"valid-id"}]}"""))
        assertEquals(listOf("valid-id"), AccessClient(config).listModels())
    }

    @Test fun modelCatalogErrorsAreSanitizedAndNotAutomaticallyRetried() {
        for (status in listOf(401, 403, 404, 405, 429, 503)) {
            upstream.enqueue(mock("private body with user-model-key computer-token", status))
            val error = failure { AccessClient(config).listModels() }
            assertEquals(if (status in setOf(404, 405)) "models_unsupported" else "http_$status", error.code)
            assertFalse(error.message.orEmpty().contains("user-model-key"))
            assertFalse(error.message.orEmpty().contains("computer-token"))
            assertFalse(error.message.orEmpty().contains("private body"))
            assertEquals("/v1/models", upstream.takeRequest().path)
        }
        assertEquals(6, upstream.requestCount); assertEquals(0, computer.requestCount)
    }

    @Test fun modelCatalogDoesNotFollowRedirectsWithProviderKey() {
        upstream.enqueue(MockResponse().setResponseCode(302).addHeader("Location",
            computer.url("/models").newBuilder().host("127.0.0.1").build()))
        assertEquals("redirect", failure { AccessClient(config).listModels() }.code)
        assertEquals(1, upstream.requestCount); assertEquals(0, computer.requestCount)
    }

    @Test fun deepseekOfficialUsesDocumentedNonThinkingJsonRequest() {
        val body = AgentContract.completionPayload(config.copy(apiBaseUrl = "https://api.deepseek.com"), request, 512)
        assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
        assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
        assertEquals(512, body.getInt("max_tokens"))
        assertEquals("my-model", body.getString("model"))
        assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("JSON"))
    }

    @Test fun cloudModeUsesOnlyComputerTokenAndCannotOverrideModel() = runBlocking {
        computer.enqueue(mock(serverReply("cloud", "deepseek")))
        val result = AccessClient(config.copy(mode = AccessMode.CLOUD)).request(request)
        val sent = computer.takeRequest()
        assertEquals("/v1/agent", sent.path)
        assertEquals("Bearer computer-token", sent.getHeader("Authorization"))
        val body = JSONObject(sent.body.readUtf8())
        assertEquals("cloud", body.getString("profile"))
        assertFalse(body.has("model")); assertFalse(body.has("api_base_url"))
        assertFalse(body.toString().contains("user-model-key"))
        assertEquals(0, upstream.requestCount)
        assertEquals("deepseek-configured", JSONObject(result.content).getJSONObject("_xh_meta").getString("model"))
    }

    @Test fun hybridAcceptsReviewOnlyFromFinetunedModel() = runBlocking {
        computer.enqueue(mock(serverReply("hybrid", "finetuned_4b")))
        val result = AccessClient(config.copy(mode = AccessMode.HYBRID)).request(request)
        assertEquals("qwen4b-review", JSONObject(result.content).getJSONObject("_xh_meta").getString("model"))
        computer.enqueue(mock(serverReply("hybrid", "deepseek")))
        assertEquals("wrong_route", failure { AccessClient(config.copy(mode = AccessMode.HYBRID)).request(request) }.code)
    }

    @Test fun hybridDebugStillUsesDeepseek() = runBlocking {
        val content = """{"evidence":["报错"],"possible_causes":["原因"],"suggestions":["建议"],"verification_steps":["测试"],"needs_more_info":false}"""
        computer.enqueue(mock(serverReply("hybrid", "deepseek", "debugger", content)))
        val result = AccessClient(config.copy(mode = AccessMode.HYBRID)).request(request.copy(role = "debugger"))
        assertTrue(AccessAttribution.describe(result.content).contains("deepseek-configured"))
    }

    @Test fun unconfiguredHybridDoesNotFallbackOrRetry() {
        computer.enqueue(mock("""{"error":{"code":"review_model_not_configured","message":"4B 尚未部署","retryable":false}}""", 503))
        val error = failure { AccessClient(config.copy(mode = AccessMode.HYBRID)).request(request) }
        assertEquals("review_model_not_configured", error.code)
        assertFalse(error.retryable)
        assertEquals(1, computer.requestCount); assertEquals(0, upstream.requestCount)
    }

    @Test fun oldServerResponseIsNotMistakenForNewRouting() {
        computer.enqueue(mock("""{"success":true,"content":"{\"issues\":[]}","finish_reason":"stop"}"""))
        assertEquals("wrong_route", failure { AccessClient(config.copy(mode = AccessMode.HYBRID)).request(request) }.code)
    }

    @Test fun truncationAndReasoningOnlyOutputAreRejected() {
        upstream.enqueue(mock(reply(finish = "length")))
        assertEquals("incomplete_output", failure { AccessClient(config).request(request) }.code)
        val body = JSONObject(reply())
        body.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            .put("content", JSONObject.NULL).put("reasoning_content", "reasoning only")
        upstream.enqueue(mock(body.toString()))
        assertEquals("empty_output", failure { AccessClient(config).request(request) }.code)
    }

    @Test fun malformedStageFailsBeforeWorkflowCanContinue() {
        upstream.enqueue(mock(reply("""{"issues":["unsupported issue"]}""")))
        assertEquals("invalid_stage_output", failure { AccessClient(config).request(request) }.code)
    }

    @Test fun providerErrorsDoNotExposeKeysOrPrivateBodies() {
        upstream.enqueue(mock("private provider body user-model-key", 401))
        val error = failure { AccessClient(config).request(request) }
        assertEquals("http_401", error.code)
        assertFalse(error.message.orEmpty().contains("user-model-key"))
        assertFalse(error.message.orEmpty().contains("private provider"))
    }

    @Test fun redirectsAreNotFollowedAndTimeoutIsReported() {
        upstream.enqueue(MockResponse().setResponseCode(307).addHeader("Location", computer.url("/steal")))
        assertEquals("redirect", failure { AccessClient(config).request(request) }.code)
        assertEquals(0, computer.requestCount)
        upstream.enqueue(mock(reply()).setBodyDelay(200, TimeUnit.MILLISECONDS))
        assertEquals("timeout", failure { AccessClient(config, JsonTransport(true, 30)).request(request) }.code)
    }

    @Test fun actualTeammateWorkflowPassesResultsAcrossAllStages() = runBlocking {
        val contents = listOf(
            """{"goal":"输出1","inputs_outputs":"无输入，输出1","constraints":[],"open_questions":[]}""",
            """{"code":"print(1)\n","explanation":"输出1","key_points":[],"assumptions":[]}""",
            """{"issues":[]}""",
            """{"code":"print(1)\n","changes":["保留原代码"]}""",
        )
        contents.forEach { upstream.enqueue(mock(reply(it))) }
        val states = RealWorkflow(AccessClient(config)).run(TaskInput("输出1", "Python", ""), emptyStages(), 0) {}
        assertTrue(states.all { it.status == "succeeded" })
        for ((index, role) in listOf("analyst", "generator", "reviewer", "reviser").withIndex()) {
            val body = JSONObject(upstream.takeRequest().body.readUtf8())
            val context = JSONObject(body.getJSONArray("messages").getJSONObject(1).getString("content"))
            assertEquals(index, context.getJSONObject("previous_stages").length())
            assertEquals(role, JSONObject(states[index].raw).getString("role"))
            assertEquals("custom", JSONObject(states[index].raw).getJSONObject("_xh_meta").getString("mode"))
        }
    }

    @Test fun workflowStopsAfterFailedStage() = runBlocking {
        upstream.enqueue(mock(reply("bad JSON")))
        val states = RealWorkflow(AccessClient(config)).run(TaskInput("输出1", "Python", ""), emptyStages(), 0) {}
        assertEquals("failed", states.first().status)
        assertTrue(states.drop(1).all { it.status == "pending" })
        assertEquals(1, upstream.requestCount)
    }

    @Test fun legacyRunnerStillWorksWithoutModelConfiguration() = runBlocking {
        computer.enqueue(mock("""{"success":true,"status":"finished","stdout":"1\n","stderr":"","exit_code":0,"limits":{"network":"none"}}"""))
        val result = AccessClient(config.copy(mode = AccessMode.CLOUD, apiKey = "", apiModel = "")).execute("Python", "print(1)", "")
        assertEquals(0, result.exitCode)
        assertEquals("网络关闭", result.limits)
        assertEquals(0, upstream.requestCount)
        assertEquals("/v1/execute", computer.takeRequest().path)
    }

    @Test fun computerRunnerShowsActualResourceLimits() = runBlocking {
        computer.enqueue(mock("""{"success":true,"status":"finished","stdout":"1\n","stderr":"","exit_code":0,"limits":{"timeout_seconds":12,"memory_mb":256,"cpu":0.75,"pids":20,"output_bytes_per_stream":4096,"network":"none"}}"""))
        val result = AccessClient(config.copy(mode = AccessMode.CLOUD)).execute("C", "int main(){return 0;}", "")
        assertEquals("时间上限 12 秒 · 内存上限 256 MB · CPU 上限 0.75 核 · 进程及线程数上限 20 · 每路输出上限 4096 字节 · 网络关闭", result.limits)
    }

    @Test fun pythonFallbackSendsCodeAndInputToComputerRunner() = runBlocking {
        computer.enqueue(mock("""{"success":true,"status":"finished","stdout":"42\n","stderr":"","exit_code":0,"limits":{"network":"none"}}"""))
        val client = AccessClient(config.copy(mode = AccessMode.CLOUD, apiKey = "", apiModel = ""))
        val result = runPythonWithFallback("设备不兼容", { throw AssertionError("local must not run") }, {},
            { client.execute("Python", "print(input())", "42") })
        val sent = computer.takeRequest()
        val body = JSONObject(sent.body.readUtf8())
        assertEquals("/v1/execute", sent.path)
        assertEquals("Python", body.getString("language"))
        assertEquals("print(input())", body.getString("code"))
        assertEquals("42", body.getString("stdin"))
        assertEquals("42\n", result.stdout)
        assertTrue(result.limits.contains("电脑运行"))
        assertEquals(0, upstream.requestCount)
    }

    @Test fun unpairedPhoneDoesNotTryLegacyComputerAddressForExecution() {
        for (mode in listOf(AccessMode.BASIC, AccessMode.CUSTOM)) {
            val error = failure { AccessClient(config.copy(mode = mode)).execute("C", "int main(){return 0;}", "") }
            assertEquals("pairing_required", error.code)
            assertTrue(error.message.orEmpty().contains("扫码绑定电脑"))
        }
        assertEquals(0, computer.requestCount)
        assertEquals(0, upstream.requestCount)
    }

    @Test fun analysisAcceptsDeepseekInputOutputListsAndPassesThemToGenerator() = runBlocking {
        upstream.enqueue(mock(reply("""{"goal":"数组最大值","inputs_outputs":{"inputs":["一组整数","元素个数"],"outputs":["最大值","空数组时提示"]},"constraints":[],"open_questions":[]}""")))
        upstream.enqueue(mock(reply("bad JSON"))) // Stop after inspecting the generated-stage request.
        val states = RealWorkflow(AccessClient(config)).run(TaskInput("数组最大值", "C", ""), emptyStages(), 0) {}
        assertEquals("succeeded", states[0].status)
        assertEquals("failed", states[1].status)
        val normalized = JSONObject(states[0].raw).getString("inputs_outputs")
        assertEquals("输入：一组整数；元素个数\n输出：最大值；空数组时提示", normalized)
        upstream.takeRequest()
        val generator = JSONObject(upstream.takeRequest().body.readUtf8())
        val context = JSONObject(generator.getJSONArray("messages").getJSONObject(1).getString("content"))
        assertEquals(normalized, context.getJSONObject("previous_stages").getJSONObject("analyst").getString("inputs_outputs"))
    }

    @Test fun analysisDoesNotInventMissingInputsOutputsOrAcceptInvalidTypes() {
        for (io in listOf("{}", """{"inputs":["x"]}""", """{"inputs":null,"outputs":["y"]}""",
            """{"inputs":[{"bad":"object"}],"outputs":["y"]}""", """{"inputs":["x"],"outputs":["y"],"extra":"keep this"}""")) {
            val content = JSONObject().put("goal", "任务").put("inputs_outputs", JSONObject(io))
                .put("constraints", JSONArray()).put("open_questions", JSONArray())
            assertEquals("invalid_stage_output", failure { AgentContract.parse("analyst", content.toString()) }.code)
        }
    }

    @Test fun analysisAcceptsTextPairsAndWindowsMarkdownFences() {
        val content = """{"goal":"任务","inputs_outputs":{"inputs":"整数","outputs":"最大值"},"constraints":[],"open_questions":[]}"""
        assertEquals("输入：整数\n输出：最大值", AgentContract.parse("analyst", "```JSON\r\n$content\r\n```").getString("inputs_outputs"))
        val error = failure { AgentContract.parse("analyst", """{"goal":"任务"}""") }
        assertTrue(error.message.orEmpty().contains("inputs_outputs"))
        assertFalse(error.message.orEmpty().contains("调整请求"))
    }

    @Test fun capabilitiesDescribeConfigurationOnly() = runBlocking {
        computer.enqueue(mock("""{"success":true,"protocol":"xiaohang-access-v1","cloud_configured":true,"hybrid_configured":false,"cloud_model":"deepseek-fixture","review_model":null,"runner_enabled":false}"""))
        val caps = AccessClient(config).capabilities()
        assertTrue(caps.cloudConfigured); assertFalse(caps.hybridConfigured); assertNull(caps.reviewModel)
    }

    @Test fun invalidBaseUrlsAndSecretLoggingAreRejected() {
        for (url in listOf("http://remote.example", "https://user:key@example.org", "https://example.org?key=secret", "https://example.org/v1/chat/completions")) {
            assertThrows(java.io.IOException::class.java) { config.copy(apiBaseUrl = url).validate(false) }
        }
        assertFalse(config.toString().contains("user-model-key"))
        assertFalse(config.toString().contains("computer-token"))
    }

    @Test fun encryptedConfigurationRoundTripsAndDetectsTampering() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val crypto = SecretCipher { key }
        val plain = "user-model-key|computer-token|中文配置".toByteArray(Charsets.UTF_8)
        val first = crypto.encrypt(plain)
        assertArrayEquals(plain, crypto.decrypt(first))
        assertFalse(first.contentEquals(crypto.encrypt(plain)))
        assertFalse(String(first, Charsets.ISO_8859_1).contains("user-model-key"))
        first[first.lastIndex] = (first.last().toInt() xor 1).toByte()
        assertThrows(java.security.GeneralSecurityException::class.java) { crypto.decrypt(first) }
    }
}
