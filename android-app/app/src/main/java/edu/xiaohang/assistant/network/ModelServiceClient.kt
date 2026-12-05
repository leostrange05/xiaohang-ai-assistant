package edu.xiaohang.assistant.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Provisional fields from docs/interface-draft.md; the endpoint must be agreed with C. */
data class ModelRequest(val role: String, val language: String, val instruction: String, val context: String)
data class ModelResponse(val content: String, val finishReason: String?)

interface ModelServiceClient {
    suspend fun request(request: ModelRequest): ModelResponse
}

class HttpModelServiceClient(private val endpoint: String) : ModelServiceClient {
    override suspend fun request(request: ModelRequest): ModelResponse = withContext(Dispatchers.IO) {
        val url = URL(endpoint)
        require(url.protocol.equals("https", ignoreCase = true)) { "模型服务地址必须使用 HTTPS" }
        val connection = (url.openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val json = JSONObject().put("role", request.role).put("language", request.language)
                .put("instruction", request.instruction).put("context", request.context)
            connection.outputStream.use { it.write(json.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("模型服务请求失败（HTTP $status）")
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val response = JSONObject(body)
            if (!response.optBoolean("success", false)) throw IOException("模型服务未能完成请求")
            val content = if (response.isNull("content")) "" else response.optString("content").trim()
            if (content.isEmpty()) throw IOException("模型服务返回了空内容")
            val finishReason = if (response.isNull("finish_reason")) null else response.optString("finish_reason").takeIf { it.isNotBlank() }
            ModelResponse(content, finishReason)
        } finally {
            connection.disconnect()
        }
    }
}
