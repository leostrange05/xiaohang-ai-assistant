package edu.xiaohang.assistant.python

import android.content.Context
import android.os.Build
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import edu.xiaohang.assistant.network.ExecutionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.coroutines.resume

/** Offline WASM CPython inside the WebView sandbox, with no native JavaScript bridge. */
class LocalPythonRunner(private val context: Context) {
    suspend fun execute(code: String, stdin: String, limits: PythonLimits = PythonLimits()): ExecutionResult = withContext(Dispatchers.Main) {
        if (code.length > 16000 || stdin.length > 8000) throw IOException("代码最多 16000 字，标准输入最多 8000 字。")
        if (Build.VERSION.SDK_INT < 26 || !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROCESS) || !WebViewCompat.isMultiProcessEnabled()) {
            throw IOException("当前系统 WebView 不支持多进程隔离，无法在本机安全运行 Python。可切换到电脑 Docker，或更新系统和 WebView。")
        }
        val webView = WebView(context.applicationContext)
        try {
            webView.settings.apply {
                javaScriptEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = false
                databaseEnabled = false
                blockNetworkLoads = true
            }
            var loaded = false
            var rendererGone = false
            webView.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    val uri = request.url
                    val file = uri.path?.removePrefix("/python/")
                    val mime = files[file]
                    if (request.method != "GET" || uri.scheme != "https" || uri.host != "sandbox.invalid" ||
                        uri.port != -1 || uri.query != null || uri.fragment != null || uri.path != "/python/$file" || mime == null) {
                        return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                    }
                    return try {
                        WebResourceResponse(mime, null, 200, "OK", mapOf(
                            "Content-Security-Policy" to "default-src 'none'; script-src 'self' 'unsafe-eval' 'wasm-unsafe-eval'; worker-src 'self'; connect-src 'self';",
                            "Cache-Control" to "no-store",
                            "X-Content-Type-Options" to "nosniff"
                        ), context.assets.open("python/$file"))
                    } catch (_: IOException) {
                        WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                    }
                }
                override fun onPageFinished(view: WebView, url: String) { loaded = true }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    rendererGone = true
                    return true
                }
            }
            webView.loadUrl("https://sandbox.invalid/python/index.html")
            // Startup gets a separate 60-second budget; execution has its own deadline in the worker host.
            val response = withTimeoutOrNull(60_000L + limits.timeoutSeconds * 1000L) {
                while (!loaded) {
                    if (rendererGone) throw IOException("Python 沙箱进程异常退出，请重试。")
                    delay(100)
                }
                webView.evaluateJavascript("startPython(${JSONObject.quote(code)}, ${JSONObject.quote(stdin)}, ${limits.timeoutSeconds}, ${limits.outputChars})", null)
                var result: String? = null
                while (result == null) {
                    if (rendererGone) throw IOException("Python 沙箱进程异常退出，请检查设备内存后重试。")
                    delay(150)
                    val raw = evaluate(webView, "JSON.stringify(window.pythonResult)")
                    if (raw != "null" && raw != null) {
                        val value = JSONObject("{\"v\":$raw}").optString("v")
                        if (value != "null" && value.isNotBlank()) result = value
                    }
                }
                result
            } ?: throw IOException("本地 Python 启动超时，请检查系统 WebView 或稍后重试。")
            val json = try { JSONObject(response) } catch (_: Exception) { throw IOException("本地 Python 返回了无效结果。") }
            if (json.optString("status") == "error") throw IOException(json.optString("stderr").take(500))
            ExecutionResult(
                status = json.optString("status"),
                stdout = json.optString("stdout").takeCodePoints(limits.outputChars),
                stderr = json.optString("stderr").takeCodePoints(limits.outputChars),
                exitCode = if (json.isNull("exitCode")) null else json.optInt("exitCode"),
                limits = "本机 WebView 沙箱 · 最长 ${limits.timeoutSeconds} 秒 · 单路输出最多 ${limits.outputChars} 字符 · 禁止网络"
            )
        } finally {
            webView.stopLoading()
            webView.destroy()
        }
    }

    private suspend fun evaluate(view: WebView, script: String): String? = suspendCancellableCoroutine { continuation ->
        view.evaluateJavascript(script) { if (continuation.isActive) continuation.resume(it) }
    }

    private fun String.takeCodePoints(limit: Int): String =
        if (codePointCount(0, length) <= limit) this else substring(0, offsetByCodePoints(0, limit))

    companion object {
        private val files = mapOf(
            "index.html" to "text/html", "host.js" to "application/javascript", "worker.js" to "application/javascript",
            "pyodide.js" to "application/javascript", "pyodide.asm.js" to "application/javascript",
            "pyodide.asm.wasm" to "application/wasm", "python_stdlib.zip" to "application/zip",
            "pyodide-lock.json" to "application/json"
        )
    }
}
