package edu.xiaohang.assistant.connections

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class AccessStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "model-access.enc"))
    private val cipher = SecretCipher(::key)

    private fun key(): SecretKey = synchronized(AccessStore::class.java) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("xiaohang.model-access.v1", null) as? SecretKey) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        ).apply {
            init(KeyGenParameterSpec.Builder("xiaohang.model-access.v1",
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    fun load(fallbackUrl: String = ""): AccessConfig {
        if (!file.baseFile.exists()) return AccessConfig(computerBaseUrl = fallbackUrl)
        try {
            val json = JSONObject(String(cipher.decrypt(file.readFully()), Charsets.UTF_8))
            return AccessConfig(
                mode = if (json.getString("mode") == "custom") AccessMode.CUSTOM else AccessMode.BASIC,
                apiBaseUrl = json.getString("api_base"), apiModel = json.getString("api_model"),
                apiKey = json.getString("api_key"), compatibleJsonMode = json.getBoolean("json_mode"),
                computerBaseUrl = json.getString("computer_base"), computerToken = json.getString("computer_token"),
                computerFingerprint = json.optString("computer_fingerprint"),
                deviceId = json.optString("device_id"), deviceName = json.optString("device_name"),
            )
        } catch (_: Exception) { throw IOException("已保存配置无法解密，请在接入设置中重新填写并保存") }
    }

    fun save(config: AccessConfig) {
        try {
            val json = JSONObject().put("mode", config.mode.wire).put("api_base", config.apiBaseUrl)
                .put("api_model", config.apiModel).put("api_key", config.apiKey)
                .put("json_mode", config.compatibleJsonMode).put("computer_base", config.computerBaseUrl)
                .put("computer_token", config.computerToken)
                .put("computer_fingerprint", config.computerFingerprint)
                .put("device_id", config.deviceId).put("device_name", config.deviceName)
            val encrypted = cipher.encrypt(json.toString().toByteArray(Charsets.UTF_8))
            val stream = file.startWrite()
            try { stream.write(encrypted); file.finishWrite(stream) }
            catch (e: Exception) { file.failWrite(stream); throw e }
        } catch (_: Exception) { throw IOException("接入配置保存失败，请检查设备存储空间") }
    }

    fun savedServiceToken(): String = try { load().computerToken } catch (_: IOException) { "" }
}
