package edu.xiaohang.assistant.python

import android.os.Build
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

object PythonPlatformSupport {
    fun description(): String {
        val provider = if (Build.VERSION.SDK_INT < 26) null else try {
            WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" }
        } catch (_: RuntimeException) { null } catch (_: LinkageError) { null }
        return "Android ${Build.VERSION.RELEASE} · WebView ${provider ?: "未知"}"
    }

    /** A null result means basic prerequisites are present; initialization can still fail. */
    fun issue(): String? {
        if (Build.VERSION.SDK_INT < 26) return "Android 版本低于 8.0，无法使用本机 Python 沙箱"
        return try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROCESS) || !WebViewCompat.isMultiProcessEnabled())
                "系统 WebView 不支持或未启用多进程隔离" else null
        } catch (_: RuntimeException) {
            "系统 WebView 不可用，无法检查本机 Python 隔离"
        } catch (_: LinkageError) {
            "系统 WebView 版本不兼容本机 Python 隔离"
        }
    }
}
