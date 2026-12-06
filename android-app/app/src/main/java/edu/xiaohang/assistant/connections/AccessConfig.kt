package edu.xiaohang.assistant.connections

import java.io.IOException
import java.net.URI

enum class AccessMode(val wire: String, val title: String, val description: String) {
    BASIC("managed", "基础模式", "扫码绑定电脑，由管理员提供和分配 AI"),
    CUSTOM("custom", "高级模式", "配置自己的 API，手机直接连接模型服务"),
    CLOUD("cloud", "云端协作", "通过电脑服务，使用 DeepSeek 完成各阶段"),
    HYBRID("hybrid", "混合协作", "DeepSeek 负责主流程，微调 4B 专门审查"),
}

data class AccessConfig(
    val mode: AccessMode = AccessMode.BASIC,
    val apiBaseUrl: String = "https://api.deepseek.com",
    val apiModel: String = "",
    val apiKey: String = "",
    val compatibleJsonMode: Boolean = false,
    val computerBaseUrl: String = "",
    val computerToken: String = "",
    val computerFingerprint: String = "",
    val deviceId: String = "",
    val deviceName: String = "",
) {
    val paired: Boolean get() = deviceId.isNotBlank() && computerToken.isNotBlank() &&
        computerFingerprint.matches(Regex("[a-f0-9]{64}"))
    // Do not let generated data-class logging reveal credentials.
    override fun toString() = "AccessConfig(mode=${mode.wire}, credentials=redacted)"

    fun validate(allowLocalHttp: Boolean) {
        if (mode == AccessMode.CUSTOM) {
            endpoint(apiBaseUrl, "chat/completions", allowLocalHttp)
            if (apiModel.isBlank() || apiKey.isBlank()) throw IOException("请填写模型 ID 和 API Key")
        } else {
            if (mode == AccessMode.BASIC && !paired) throw IOException("请先扫码绑定电脑，再使用基础模式")
            endpoint(computerBaseUrl, "v1/agent", allowLocalHttp)
        }
        if (apiKey.any { it == '\r' || it == '\n' } || computerToken.any { it == '\r' || it == '\n' }) {
            throw IOException("密钥或令牌不能包含换行")
        }
    }
}

internal fun endpoint(baseUrl: String, path: String, allowLocalHttp: Boolean): URI {
    val base = try { URI(baseUrl.trim().trimEnd('/') + "/") }
        catch (_: Exception) { throw IOException("接口基础地址格式无效") }
    val localHttp = allowLocalHttp && base.scheme == "http" &&
        base.host in setOf("127.0.0.1", "localhost", "10.0.2.2")
    if (base.host.isNullOrBlank() || (base.scheme != "https" && !localHttp) ||
        base.rawUserInfo != null || base.rawQuery != null || base.rawFragment != null) {
        throw IOException("请填写 HTTPS 基础地址；调试版仅支持本机或模拟器本机 HTTP")
    }
    if (listOf("/chat/completions", "/models", "/v1/agent", "/v1/execute").any { base.path.trimEnd('/').endsWith(it) }) {
        throw IOException("请填写基础地址，不要包含具体接口路径")
    }
    return base.resolve(path)
}
