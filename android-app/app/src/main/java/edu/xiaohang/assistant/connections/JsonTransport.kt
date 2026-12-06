package edu.xiaohang.assistant.connections

import edu.xiaohang.assistant.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

class AccessFailure(val code: String, message: String, val retryable: Boolean = false) : IOException(message)

class JsonTransport(
    private val allowLocalHttp: Boolean = BuildConfig.DEBUG,
    private val readTimeoutMillis: Int = 90_000,
) {
    suspend fun send(base: String, path: String, token: String, payload: JSONObject? = null,
                     computer: Boolean = false, certificatePin: String = ""): JSONObject = withContext(Dispatchers.IO) {
        if (token.any { it == '\r' || it == '\n' }) throw AccessFailure("invalid_token", "令牌不能包含换行")
        val connection = endpoint(base, path, allowLocalHttp).toURL().openConnection() as HttpURLConnection
        try {
            if (certificatePin.isNotEmpty()) {
                if (!computer || connection !is HttpsURLConnection) throw AccessFailure("https_required", "电脑配对必须使用 HTTPS")
                ComputerIdentity.configure(connection, certificatePin)
            }
            connection.apply {
                requestMethod = if (payload == null) "GET" else "POST"
                connectTimeout = 15_000; readTimeout = readTimeoutMillis
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            if (payload != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            if (status in 300..399) throw AccessFailure("redirect", "接口返回重定向，请核对基础地址")
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val text = StringBuilder()
                val chars = CharArray(4096)
                while (true) {
                    val count = reader.read(chars)
                    if (count < 0) break
                    if (text.length + count > 1_048_576) throw AccessFailure("response_too_large", "接口响应超过大小限制")
                    text.append(chars, 0, count)
                }
                text.toString()
            }.orEmpty()
            if (status !in 200..299) {
                if (computer) {
                    val parsed = runCatching { JSONObject(body).getJSONObject("error") }.getOrNull()
                    if (parsed != null && parsed.opt("message") is String) {
                        throw AccessFailure(parsed.optString("code", "service_error"), parsed.getString("message"),
                            parsed.optBoolean("retryable", false))
                    }
                }
                val message = when (status) {
                    401, 403 -> "认证失败，请检查${if (computer) "电脑服务令牌" else "API Key 和模型权限"}"
                    402 -> "模型账户余额或额度不足"
                    404 -> "接口不存在，请核对地址和电脑服务版本"
                    429 -> "接口限流，请稍后重试"
                    in 500..599 -> "模型或电脑服务暂不可用（HTTP $status）"
                    else -> "接口拒绝请求，请核对模型名和协议（HTTP $status）"
                }
                throw AccessFailure("http_$status", message, status in setOf(408, 429, 502, 503, 504))
            }
            JSONObject(body)
        } catch (e: AccessFailure) { throw e }
        catch (_: SSLException) { throw AccessFailure("certificate_rejected", "无法确认服务身份或证书已过期；电脑连接请重新扫码核对") }
        catch (_: SocketTimeoutException) { throw AccessFailure("timeout", "等待模型或电脑服务超时", true) }
        catch (_: JSONException) { throw AccessFailure("invalid_response", "接口返回了无效 JSON", true) }
        catch (_: IOException) { throw AccessFailure("unreachable", "无法连接，请检查地址、网络与服务状态", true) }
        finally { connection.disconnect() }
    }
}
