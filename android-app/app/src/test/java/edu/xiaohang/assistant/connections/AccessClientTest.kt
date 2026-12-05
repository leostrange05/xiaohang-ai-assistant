package edu.xiaohang.assistant.connections

import edu.xiaohang.assistant.network.ModelRequest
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

    @Test fun runnerDoesNotRequireApiKeyInCustomMode() = runBlocking {
        computer.enqueue(mock("""{"success":true,"status":"finished","stdout":"1\n","stderr":"","exit_code":0,"limits":{"network":"none"}}"""))
        assertEquals(0, AccessClient(config.copy(apiKey = "", apiModel = "")).execute("Python", "print(1)", "").exitCode)
        assertEquals(0, upstream.requestCount)
        assertEquals("/v1/execute", computer.takeRequest().path)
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
