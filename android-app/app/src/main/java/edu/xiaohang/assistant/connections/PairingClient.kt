package edu.xiaohang.assistant.connections

import org.json.JSONObject

internal data class PairingCode(val base: String, val fingerprint: String, val code: String) {
    override fun toString() = "PairingCode(redacted)"
    companion object {
        fun parse(text: String, nowSeconds: Long = System.currentTimeMillis() / 1000): PairingCode {
            try {
                require(text.length <= 8192)
                val value = JSONObject(text)
                require(value.getString("type") == "xiaohang-pair" && value.getInt("version") == 1)
                val base = value.getString("base_url").trimEnd('/')
                val uri = endpoint(base, "v1/pair", false)
                require(uri.scheme == "https")
                val pin = value.getString("certificate_sha256").lowercase()
                require(pin.matches(Regex("[a-f0-9]{64}")))
                val code = value.getString("code")
                require(code.matches(Regex("[a-zA-Z0-9_-]{32,128}")))
                if (value.getLong("expires_at") <= nowSeconds) throw AccessFailure("pairing_expired", "配对码已过期，请在电脑上重新生成；也请核对手机时间")
                return PairingCode(base, pin, code)
            } catch (e: AccessFailure) { throw e }
            catch (_: Exception) { throw AccessFailure("invalid_pairing_code", "这不是有效的小航电脑配对码") }
        }
    }
}

data class DevicePolicy(val id: String, val name: String, val profile: String, val revision: Int,
                        val used: Int, val quota: Int, val configured: Boolean) {
    val title: String get() = if (profile == "hybrid") "DeepSeek + 微调 4B 审查" else "普通 DeepSeek"
    companion object {
        fun parse(value: JSONObject, configured: Boolean = true): DevicePolicy {
            try {
                val profile = value.getString("profile")
                val id = value.getString("id")
                val revision = value.getInt("revision")
                require(profile in setOf("cloud", "hybrid") && id.isNotBlank() && revision > 0)
                return DevicePolicy(id, value.getString("name"), profile, revision,
                    value.getInt("used"), value.getInt("quota"), configured)
            } catch (_: Exception) { throw AccessFailure("invalid_device_policy", "电脑返回了无效授权，请更新电脑服务") }
        }
    }
}

class PairingClient(private val http: JsonTransport = JsonTransport()) {
    suspend fun pair(text: String, name: String, previous: AccessConfig): AccessConfig {
        val qr = PairingCode.parse(text)
        if (name.isBlank() || name.length > 60 || name.any { it.isISOControl() }) throw AccessFailure("invalid_name", "设备名称应为 1–60 字")
        val payload = JSONObject().put("code", qr.code).put("name", name.trim())
        if (previous.paired && previous.computerFingerprint == qr.fingerprint) payload.put("existing_token", previous.computerToken)
        val result = http.send(qr.base, "v1/pair", "", payload, computer = true, certificatePin = qr.fingerprint)
        val deviceData = result.optJSONObject("device")
            ?: throw AccessFailure("invalid_pairing_response", "电脑返回的配对信息不完整，请重新生成配对码")
        val device = DevicePolicy.parse(deviceData)
        val token = result.opt("device_token") as? String
            ?: throw AccessFailure("invalid_pairing_response", "电脑返回的配对信息不完整，请重新生成配对码")
        if (!token.startsWith("xh_device_") || token.length > 256) throw AccessFailure("invalid_device_token", "电脑授权响应无效，请重新配对")
        return previous.copy(computerBaseUrl = qr.base, computerFingerprint = qr.fingerprint,
            computerToken = token, deviceId = device.id, deviceName = device.name)
    }
}
