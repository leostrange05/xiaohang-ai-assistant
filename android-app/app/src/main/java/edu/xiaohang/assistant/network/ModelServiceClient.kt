package edu.xiaohang.assistant.network

import edu.xiaohang.assistant.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class ModelRequest(val role: String, val language: String, val instruction: String, val context: String)
data class ModelResponse(val content: String, val finishReason: String?)
data class ExecutionResult(val status: String, val stdout: String, val stderr: String, val exitCode: Int?, val limits: String)

interface ModelServiceClient {
    suspend fun request(request: ModelRequest): ModelResponse
    suspend fun execute(language: String, code: String, stdin: String): ExecutionResult
}

class HttpModelServiceClient(private val baseUrl: String, private val serviceToken: String = "") : ModelServiceClient {
    private fun endpoint(path: String): URL {
        val uri = try { URI(baseUrl.trim().trimEnd('/')) } catch (_: Exception) { throw IOException("服务地址格式无效") }
        val host = uri.host ?: throw IOException("请填写完整服务地址")
        val localDebug = BuildConfig.DEBUG && uri.scheme == "http" && host in setOf("10.0.2.2", "127.0.0.1", "localhost")
        if (uri.scheme != "https" && !localDebug) throw IOException("服务地址须使用 HTTPS；调试版仅允许模拟器本机 HTTP")
        if (uri.userInfo != null || uri.query != null || uri.fragment != null || (!uri.path.isNullOrEmpty() && uri.path != "/")) {
            throw IOException("请填写不含路径、凭据或参数的服务根地址")
        }
        return URL(uri.toString().trimEnd('/') + path)
    }

    private suspend fun post(path: String, payload: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val conn = (endpoint(path).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 90_000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            if (serviceToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $serviceToken")
        }
        try {
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = try { JSONObject(body) } catch (_: Exception) { throw IOException("服务返回了无效响应（HTTP $status）") }
            if (status !in 200..299 || !json.optBoolean("success", false)) {
                throw IOException(json.optString("error_message").takeIf { it.isNotBlank() } ?: "服务请求失败（HTTP $status）")
            }
            json
        } finally { conn.disconnect() }
    }

    override suspend fun request(request: ModelRequest): ModelResponse {
        val json = post("/v1/agent", JSONObject().put("role", request.role).put("language", request.language)
            .put("instruction", request.instruction).put("context", request.context))
        val content = if (json.isNull("content")) "" else json.optString("content").trim()
        if (content.isEmpty()) throw IOException("模型服务返回了空内容")
        val finish = if (json.isNull("finish_reason")) null else json.optString("finish_reason")
        if (finish in setOf("length", "max_tokens", "content_filter")) throw IOException("模型回答被截断或过滤，请重试")
        return ModelResponse(content, finish)
    }

    override suspend fun execute(language: String, code: String, stdin: String): ExecutionResult {
        val json = post("/v1/execute", JSONObject().put("language", language).put("code", code).put("stdin", stdin))
        val limits = json.optJSONObject("limits")
        val description = if (limits == null) "" else "时间 ${limits.optInt("timeout_seconds")} 秒 · 内存 ${limits.optInt("memory_mb")} MB · CPU ${limits.optDouble("cpu")} · 网络关闭"
        return ExecutionResult(json.optString("status"), json.optString("stdout"), json.optString("stderr"), if (json.isNull("exit_code")) null else json.optInt("exit_code"), description)
    }
}
