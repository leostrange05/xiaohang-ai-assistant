package edu.xiaohang.assistant.python

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import edu.xiaohang.assistant.network.ExecutionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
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
    private var activeView: WebView? = null
    private var started = false

    /** Called on the main thread. Terminate the worker before destroying its WebView. */
    fun stop(): Boolean {
        val view = activeView ?: return false
        if (!started) return false
        view.evaluateJavascript("window.stopPython && window.stopPython()", null)
        return true
    }

    suspend fun execute(code: String, stdin: String, limits: PythonLimits = PythonLimits()): ExecutionResult = withContext(Dispatchers.Main) {
        if (code.length > 16000 || stdin.length > 8000) throw IOException("代码最多 16000 字，标准输入最多 8000 字。")
        PythonPlatformSupport.issue()?.let { throw LocalPythonUnavailable(it) }
        val webView = try { WebView(context.applicationContext) }
            catch (e: RuntimeException) { throw LocalPythonUnavailable("系统 WebView 无法启动本机 Python", e) }
            catch (e: LinkageError) { throw LocalPythonUnavailable("系统 WebView 与本机 Python 不兼容", e) }
        activeView = webView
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
            // No user code has been sent yet, so page setup failure can safely fall back.
            val pageReady = withTimeoutOrNull(15_000) {
                while (!loaded) {
                    if (rendererGone) throw LocalPythonUnavailable("系统 WebView 无法启动 Python 沙箱")
                    delay(100)
                }
                if (rendererGone) throw LocalPythonUnavailable("系统 WebView 无法启动 Python 沙箱")
                if (evaluate(webView, "typeof window.startPython === 'function'") != "true") {
                    throw LocalPythonUnavailable("系统 WebView 无法加载本机 Python 环境")
                }
                true
            } ?: false
            if (!pageReady) throw LocalPythonUnavailable("本机 Python 沙箱页面启动超时")
            val response = withTimeoutOrNull(35_000L + limits.timeoutSeconds * 1000L) {
                started = true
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
            } ?: throw IOException("本地 Python 运行环境未响应，请检查系统 WebView 或稍后重试。")
            val json = try { JSONObject(response) } catch (_: Exception) { throw IOException("本地 Python 返回了无效结果。") }
            if (json.optString("status") == "unavailable") throw LocalPythonUnavailable(json.optString("stderr").take(500))
            if (json.optString("status") == "error") throw IOException(json.optString("stderr").take(500))
            ExecutionResult(
                status = json.optString("status"),
                stdout = json.optString("stdout").takeCodePoints(limits.outputChars),
                stderr = json.optString("stderr").takeCodePoints(limits.outputChars),
                exitCode = if (json.isNull("exitCode")) null else json.optInt("exitCode"),
                limits = "本机 WebView 沙箱 · 最长 ${limits.timeoutSeconds} 秒 · 单路输出最多 ${limits.outputChars} 字符 · 禁止网络"
            )
        } catch (e: CancellationException) { throw e }
        catch (e: LocalPythonUnavailable) { throw e }
        catch (e: RuntimeException) {
            if (!started) throw LocalPythonUnavailable("系统 WebView 无法启动本机 Python", e)
            throw e
        } finally {
            activeView = null
            started = false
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
