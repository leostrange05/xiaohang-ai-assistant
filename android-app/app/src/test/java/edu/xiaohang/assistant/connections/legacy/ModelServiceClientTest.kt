package edu.xiaohang.assistant.connections.legacy

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ModelServiceClientTest {
    private lateinit var server: MockWebServer
    private lateinit var baseUrl: String
    @Volatile private var responseBody = ""
    @Volatile private var responseStatus = 200
    @Volatile private var delayMillis = 0L
    @Volatile private var capturedBody = ""
    @Volatile private var capturedPath = ""
    @Volatile private var capturedAuthorization: String? = null
    private val calls = AtomicInteger()
    private val input = ModelRequest("generator", "Python", "生成函数", "    original()\n",
        listOf("使用标准库"), 512, 0.3)

    @Before fun startServer() {
        responseBody = fixture("generate")
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls.incrementAndGet()
                capturedPath = request.path.orEmpty()
                capturedAuthorization = request.getHeader("Authorization")
                capturedBody = request.body.readUtf8()
                return MockResponse().setResponseCode(responseStatus)
                    .addHeader("Content-Type", "application/json; charset=utf-8")
                    .addHeader("X-Request-ID", "header-request-id")
                    .setBody(responseBody)
                    .setBodyDelay(delayMillis, TimeUnit.MILLISECONDS)
                    .apply { if (responseStatus in 300..399) addHeader("Location", "/redirected") }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        baseUrl = server.url("/").toString().trimEnd('/')
    }

    @After fun stopServer() { server.shutdown() }

    private fun fixture(name: String) = checkNotNull(javaClass.getResource("/model-service/$name.json")).readText()
    private fun client(token: String = "") = HttpModelServiceClient(baseUrl, token, allowCleartext = true)
    private fun failure(block: suspend () -> Unit): ModelServiceException =
        assertThrows(ModelServiceException::class.java) { runBlocking { block() } }

    @Test fun sendsFullRequestAndPreservesMockMetadata() = runBlocking {
        val result = client("service-test-token").request(input)
        val sent = JSONObject(capturedBody)
        assertEquals("/v1/generate", capturedPath)
        assertEquals("Bearer service-test-token", capturedAuthorization)
        assertEquals("generator", sent.getString("role"))
        assertEquals("生成函数", sent.getString("instruction"))
        assertEquals(input.context, sent.getString("context"))
        assertEquals("使用标准库", sent.getJSONArray("constraints").getString(0))
        assertEquals(512, sent.getInt("max_tokens"))
        assertEquals(0.3, sent.getDouble("temperature"), 0.0001)
        assertEquals("mock", result.source)
        assertEquals("mock-v1", result.model)
        assertEquals("contract-generate", result.requestId)
        assertEquals("completed", result.finishReason)
        assertFalse(result.codeExecuted)
        assertNull(result.usage)
    }

    @Test fun preservesModelContentAndTokenUsage() = runBlocking {
        val content = "    print('中文')\n"
        responseBody = JSONObject(fixture("generate")).put("source", "model")
            .put("model", "provider-model").put("content", content)
            .put("usage", JSONObject().put("prompt_tokens", 10).put("completion_tokens", 5)
                .put("total_tokens", 15)).toString()
        val result = client().request(input)
        assertEquals(content, result.content)
        assertEquals("model", result.source)
        assertEquals(TokenUsage(10, 5, 15), result.usage)
        assertNull(capturedAuthorization)
    }

    @Test fun sendsDebugEvidenceAndParsesServiceFeedback() = runBlocking {
        responseBody = fixture("debug")
        val code = "    print(values[1])\n"
        val result = client().debug(DebugRequest("Python", code,
            errorMessage = "IndentationError: unexpected indent", testOutput = "  original log\n",
            requirements = "输出第一个值", constraints = listOf("尽量小改动")))
        val sent = JSONObject(capturedBody)
        assertEquals("/v1/debug", capturedPath)
        assertEquals(code, sent.getString("code"))
        assertEquals("  original log\n", sent.getString("test_output"))
        assertEquals("输出第一个值", sent.getString("requirements"))
        assertEquals("debugger", result.response.role)
        assertEquals("mock", result.response.source)
        assertTrue(result.feedback.diagnosis.isNotBlank())
        assertTrue(result.feedback.evidence.isNotEmpty())
        assertTrue(result.feedback.verificationSteps.isNotEmpty())
        assertNull(result.feedback.suggestedCode)
    }

    @Test fun preservesSuggestedCodeWhitespace() = runBlocking {
        val body = JSONObject(fixture("debug"))
        body.getJSONObject("feedback").put("suggested_code", "    return value\n")
        responseBody = body.toString()
        assertEquals("    return value\n", client().debug(DebugRequest("Python", "code", "error"))
            .feedback.suggestedCode)
    }

    @Test fun preservesNonRetryableBudgetError() {
        responseStatus = 429
        responseBody = """{"success":false,"request_id":"budget-id","error":{"code":"request_budget_exhausted","message":"调用次数已满","retryable":false}}"""
        val error = failure { client().request(input) }
        assertEquals("request_budget_exhausted", error.code)
        assertEquals("调用次数已满", error.message)
        assertEquals("budget-id", error.requestId)
        assertEquals(429, error.httpStatus)
        assertFalse(error.retryable)
    }

    @Test fun handlesNonJsonServiceFailures() {
        responseStatus = 503
        responseBody = "<html>proxy failure</html>"
        val error = failure { client().request(input) }
        assertEquals("http_error", error.code)
        assertEquals("header-request-id", error.requestId)
        assertTrue(error.retryable)
        assertFalse(error.message.orEmpty().contains("<html>"))
    }

    @Test fun handlesAuthenticationErrors() {
        responseStatus = 401
        responseBody = """{"success":false,"request_id":"auth-id","error":{"code":"unauthorized","message":"令牌错误","retryable":false}}"""
        val error = failure { client().request(input) }
        assertEquals("unauthorized", error.code)
        assertFalse(error.retryable)
    }

    @Test fun rejectsIncompleteResponses() {
        responseBody = JSONObject(fixture("generate")).put("finish_reason", "length").toString()
        assertEquals("incomplete_output", failure { client().request(input) }.code)
    }

    @Test fun rejectsMissingOrMisleadingMetadata() {
        for ((field, value) in listOf("source" to "cached", "role" to "reviewer",
            "success" to false, "code_executed" to true, "content" to 123, "content" to "  \n")) {
            responseBody = JSONObject(fixture("generate")).put(field, value).toString()
            assertEquals(field, "invalid_response", failure { client().request(input) }.code)
        }
        responseBody = JSONObject(fixture("generate")).apply { remove("source") }.toString()
        assertEquals("invalid_response", failure { client().request(input) }.code)
    }

    @Test fun rejectsMissingDebugEvidence() {
        responseBody = JSONObject(fixture("debug")).apply {
            getJSONObject("feedback").remove("evidence")
        }.toString()
        assertEquals("invalid_response", failure { client().debug(DebugRequest("C", "code", "error")) }.code)
    }

    @Test fun rejectsMalformedSuccessfulResponse() {
        responseBody = "not JSON"
        assertEquals("invalid_response", failure { client().request(input) }.code)
    }

    @Test fun doesNotFollowRedirectOrForwardToken() {
        responseStatus = 307
        val error = failure { client("sensitive-test-token").request(input) }
        assertEquals("unexpected_redirect", error.code)
        assertEquals(1, calls.get())
    }

    @Test fun reportsTimeout() {
        delayMillis = 300
        val shortTimeout = HttpModelServiceClient(baseUrl, allowCleartext = true, readTimeoutMillis = 50)
        assertEquals("service_timeout", failure { shortTimeout.request(input) }.code)
    }

    @Test fun acceptsBasePathBehindProxy() = runBlocking {
        HttpModelServiceClient("$baseUrl/prefix/", allowCleartext = true).request(input)
        assertEquals("/prefix/v1/generate", capturedPath)
    }

    @Test fun requiresExplicitHttpOptInAndRejectsUnsafeBaseUrls() {
        assertThrows(IllegalArgumentException::class.java) { HttpModelServiceClient(baseUrl) }
        for (url in listOf("https://user:pass@example.org", "https://example.org?token=secret",
            "https://example.org#fragment", "https://example.org/v1/generate")) {
            assertThrows(IllegalArgumentException::class.java) { HttpModelServiceClient(url) }
        }
    }
}
