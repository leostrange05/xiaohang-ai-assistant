package edu.xiaohang.assistant.connections.legacy

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI

interface ModelServiceClient {
    suspend fun request(request: ModelRequest): ModelResponse
    suspend fun debug(request: DebugRequest): DebugResponse
}

/** Implements docs/model-service-api.md; the token is C's service token, not a provider API key. */
class HttpModelServiceClient(
    baseUrl: String,
    private val serviceToken: String = "",
    allowCleartext: Boolean = false,
    private val connectTimeoutMillis: Int = 15_000,
    private val readTimeoutMillis: Int = 75_000,
) : ModelServiceClient {
    private val base = URI(baseUrl.trim().trimEnd('/') + "/")

    init {
        require(base.scheme == "https" || (allowCleartext && base.scheme == "http")) {
            "模型服务必须使用 HTTPS；本地 HTTP 联调需显式启用开发配置"
        }
        require(!base.host.isNullOrBlank() && base.rawUserInfo == null &&
            base.rawQuery == null && base.rawFragment == null) { "模型服务基础地址无效" }
        require(!base.path.trimEnd('/').endsWith("/v1/generate") &&
            !base.path.trimEnd('/').endsWith("/v1/debug")) { "请提供基础地址，不要包含接口路径" }
        require(serviceToken.none { it == '\r' || it == '\n' }) { "服务令牌不能包含换行" }
        require(connectTimeoutMillis > 0 && readTimeoutMillis > 0) { "超时必须大于零" }
    }

    override suspend fun request(request: ModelRequest): ModelResponse = post(
        "v1/generate",
        JSONObject().put("role", request.role).put("language", request.language)
            .put("instruction", request.instruction).put("context", request.context)
            .put("constraints", JSONArray(request.constraints))
            .put("max_tokens", request.maxTokens).put("temperature", request.temperature),
    ) { parseResponse(it, request.role) }

    override suspend fun debug(request: DebugRequest): DebugResponse = post(
        "v1/debug",
        JSONObject().put("language", request.language).put("code", request.code)
            .put("error_message", request.errorMessage).put("test_output", request.testOutput)
            .put("requirements", request.requirements)
            .put("constraints", JSONArray(request.constraints))
            .put("max_tokens", request.maxTokens).put("temperature", request.temperature),
    ) { body ->
        val response = parseResponse(body, "debugger")
        val feedback = body.getJSONObject("feedback")
        DebugResponse(response, DebugFeedback(
            diagnosis = text(feedback, "diagnosis"),
            evidence = texts(feedback, "evidence"),
            suggestions = texts(feedback, "suggestions"),
            verificationSteps = texts(feedback, "verification_steps"),
            suggestedCode = if (feedback.isNull("suggested_code")) null
                else string(feedback, "suggested_code"),
        ))
    }

    private suspend fun <T> post(path: String, payload: JSONObject, parse: (JSONObject) -> T): T =
        withContext(Dispatchers.IO) {
            val connection = base.resolve(path).toURL().openConnection() as HttpURLConnection
            var requestId: String? = null
            try {
                connection.apply {
                    requestMethod = "POST"
                    connectTimeout = connectTimeoutMillis
                    readTimeout = readTimeoutMillis
                    instanceFollowRedirects = false
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json")
                    if (serviceToken.isNotEmpty()) setRequestProperty("Authorization", "Bearer $serviceToken")
                }
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                requestId = connection.getHeaderField("X-Request-ID")
                // Never follow a redirect carrying the service token to another endpoint.
                if (status in 300..399) throw ModelServiceException(
                    "unexpected_redirect", "模型服务返回重定向，请核对基础地址。", false, requestId, status,
                )
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                    val result = StringBuilder()
                    val buffer = CharArray(4096)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        if (result.length + count > 1_048_576) throw ModelServiceException(
                            "response_too_large", "模型服务响应过大。", false, requestId, status,
                        )
                        result.append(buffer, 0, count)
                    }
                    result.toString()
                }.orEmpty()
                if (status !in 200..299) throw serviceError(body, status, requestId)
                parse(JSONObject(body))
            } catch (e: ModelServiceException) {
                throw e
            } catch (e: JSONException) {
                throw ModelServiceException("invalid_response", "模型服务响应格式无效。", true, requestId)
            } catch (e: SocketTimeoutException) {
                throw ModelServiceException("service_timeout", "连接或等待模型服务超时。", true, requestId)
            } catch (e: IOException) {
                throw ModelServiceException("service_unreachable", "无法连接模型服务，请检查地址和网络。", true, requestId)
            } finally {
                connection.disconnect()
            }
        }

    private fun parseResponse(body: JSONObject, expectedRole: String): ModelResponse {
        if (body.get("success") != true || body.get("code_executed") != false ||
            text(body, "role") != expectedRole || text(body, "source") !in setOf("mock", "model")) {
            throw JSONException("Invalid response metadata")
        }
        val requestId = text(body, "request_id")
        val finish = text(body, "finish_reason")
        if (finish != "completed") throw ModelServiceException(
            "incomplete_output", "模型服务返回了不完整的结果。", true, requestId,
        )
        val usage = if (body.isNull("usage")) null else body.getJSONObject("usage").let {
            TokenUsage(tokenCount(it, "prompt_tokens"), tokenCount(it, "completion_tokens"),
                tokenCount(it, "total_tokens"))
        }
        return ModelResponse(text(body, "content"), finish, requestId, text(body, "role"),
            text(body, "source"), text(body, "model"), usage)
    }

    private fun serviceError(body: String, status: Int, headerId: String?): ModelServiceException {
        try {
            val json = JSONObject(body)
            val error = json.getJSONObject("error")
            val retryable = error.get("retryable") as? Boolean ?: throw JSONException("Invalid retryable")
            return ModelServiceException(text(error, "code"), text(error, "message"), retryable,
                text(json, "request_id"), status)
        } catch (_: JSONException) {
            return ModelServiceException("http_error", "模型服务请求失败（HTTP $status）。",
                status in setOf(408, 429, 502, 503, 504), headerId, status)
        }
    }

    private fun string(json: JSONObject, key: String): String =
        json.get(key) as? String ?: throw JSONException("Expected string: $key")

    private fun text(json: JSONObject, key: String): String = string(json, key).also {
        if (it.isBlank()) throw JSONException("Empty field: $key")
    }

    private fun texts(json: JSONObject, key: String): List<String> {
        val values = json.getJSONArray(key)
        if (values.length() == 0) throw JSONException("Empty array: $key")
        return (0 until values.length()).map { index ->
            (values.get(index) as? String)?.takeIf { it.isNotBlank() }
                ?: throw JSONException("Invalid array entry: $key")
        }
    }

    private fun tokenCount(json: JSONObject, key: String): Long {
        val value = json.get(key)
        if (value !is Int && value !is Long) throw JSONException("Invalid token count")
        return (value as Number).toLong().also {
            if (it < 0) throw JSONException("Negative token count")
        }
    }
}
