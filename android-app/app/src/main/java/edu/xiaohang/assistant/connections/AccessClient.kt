package edu.xiaohang.assistant.connections

import android.content.Context
import edu.xiaohang.assistant.BuildConfig
import edu.xiaohang.assistant.network.ExecutionResult
import edu.xiaohang.assistant.network.ModelRequest
import edu.xiaohang.assistant.network.ModelResponse
import edu.xiaohang.assistant.network.ModelServiceClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

data class AccessCapabilities(val cloudConfigured: Boolean, val hybridConfigured: Boolean,
                              val cloudModel: String?, val reviewModel: String?, val runnerEnabled: Boolean)

class AccessClient(private val config: AccessConfig, private val http: JsonTransport = JsonTransport()) : ModelServiceClient {
    private var workflowPolicy: DevicePolicy? = null
    private val policyMutex = Mutex()

    suspend fun devicePolicy(): DevicePolicy {
        if (!config.paired) throw AccessFailure("pairing_required", "请先扫码绑定电脑")
        val result = http.send(config.computerBaseUrl, "v1/device", config.computerToken,
            computer = true, certificatePin = config.computerFingerprint)
        val device = result.optJSONObject("device")
            ?: throw AccessFailure("invalid_device_policy", "电脑返回的授权信息不完整，请检查电脑服务版本")
        val capabilities = result.optJSONObject("capabilities")
            ?: throw AccessFailure("invalid_device_policy", "电脑返回的授权信息不完整，请检查电脑服务版本")
        val policy = DevicePolicy.parse(device, capabilities.optBoolean(device.optString("profile") + "_configured"))
        if (policy.id != config.deviceId) throw AccessFailure("wrong_device", "电脑返回的设备身份不符，请重新扫码")
        return policy
    }

    private suspend fun policyForWorkflow(): DevicePolicy = policyMutex.withLock {
        workflowPolicy ?: devicePolicy().also { workflowPolicy = it }
    }
    override suspend fun request(request: ModelRequest): ModelResponse = request(request, 2048)

    /** Discovery needs a provider URL and key, but not a model ID or computer service. */
    suspend fun listModels(): List<String> {
        if (config.mode != AccessMode.CUSTOM) throw AccessFailure("models_mode", "仅自主接入可获取供应商模型列表")
        if (config.apiKey.isBlank()) throw AccessFailure("not_configured", "请先填写 API Key")
        val response = try {
            http.send(config.apiBaseUrl, "models", config.apiKey)
        } catch (e: AccessFailure) {
            if (e.code in setOf("http_404", "http_405")) {
                throw AccessFailure("models_unsupported", "该地址不支持获取模型列表，可手动填写模型 ID")
            }
            throw e
        }
        val data = response.optJSONArray("data")
            ?: throw AccessFailure("invalid_model_list", "模型列表格式不兼容，可手动填写模型 ID")
        val ids = linkedSetOf<String>()
        for (i in 0 until data.length()) {
            val id = (data.optJSONObject(i)?.opt("id") as? String)?.trim()
            if (!id.isNullOrBlank() && id.none { it.isISOControl() }) ids.add(id)
        }
        if (data.length() > 0 && ids.isEmpty()) {
            throw AccessFailure("invalid_model_list", "接口未返回有效的模型 ID，可手动填写")
        }
        return ids.toList()
    }

    suspend fun request(request: ModelRequest, maxTokens: Int): ModelResponse {
        config.validate(BuildConfig.DEBUG)
        if (request.language !in setOf("C", "Python") || request.context.length > 48000 ||
            request.instruction.length > 8000 || maxTokens !in 64..8192) {
            throw AccessFailure("invalid_request", "语言、上下文长度或输出上限无效")
        }
        return if (config.mode == AccessMode.CUSTOM) direct(request, maxTokens) else computer(request, maxTokens)
    }

    private suspend fun direct(request: ModelRequest, maxTokens: Int): ModelResponse {
        if (config.apiModel.isBlank() || config.apiKey.isBlank()) throw AccessFailure("not_configured", "请先填写模型 ID 和 API Key")
        val deepseek = endpoint(config.apiBaseUrl, "chat/completions", BuildConfig.DEBUG).host == "api.deepseek.com"
        val payload = AgentContract.completionPayload(config, request, maxTokens)
        val response = http.send(config.apiBaseUrl, "chat/completions", config.apiKey, payload)
        try {
            val choice = response.getJSONArray("choices").getJSONObject(0)
            if (choice.opt("finish_reason") != "stop") throw AccessFailure("incomplete_output", "模型回答被截断、拒绝或未正常结束", true)
            val content = choice.getJSONObject("message").opt("content") as? String
            if (content.isNullOrBlank()) throw AccessFailure("empty_output", "模型没有返回最终答案", true)
            val model = (response.opt("model") as? String)?.takeIf { it.isNotBlank() } ?: config.apiModel
            val meta = metadata(request.role, if (deepseek) "deepseek" else "compatible", model,
                UUID.randomUUID().toString(), response.optJSONObject("usage"))
            val result = AgentContract.parse(request.role, content).put("_xh_meta", meta)
            return ModelResponse(result.toString(), "completed")
        } catch (_: JSONException) { throw AccessFailure("invalid_response", "供应商响应不符合 Chat Completions 格式", true) }
    }

    private suspend fun computer(request: ModelRequest, maxTokens: Int): ModelResponse {
        // Validate role/context before sending; raw API URLs and provider keys are never sent here.
        AgentContract.messages(request)
        val policy = if (config.mode == AccessMode.BASIC) policyForWorkflow() else null
        if (policy != null && request.role in setOf("generator", "reviewer", "reviser")) {
            // Retries/history reopen create a fresh client. Keep earlier stage grants coherent too.
            val previous = JSONObject(request.context).optJSONObject("previous_stages")
            previous?.keys()?.forEach { role ->
                val meta = previous.optJSONObject(role)?.optJSONObject("_xh_meta")
                if (meta == null || meta.optString("mode") != "managed" ||
                    meta.optString("device_id") != policy.id || meta.optInt("policy_version") != policy.revision ||
                    meta.optString("profile") != policy.profile) {
                    throw AccessFailure("policy_changed", "前序阶段使用的授权方案已变化，请返回新建任务重新运行四阶段")
                }
            }
        }
        val profile = policy?.profile ?: config.mode.wire
        val payload = JSONObject().put("role", request.role).put("language", request.language)
            .put("instruction", request.instruction).put("context", request.context)
            .put("profile", config.mode.wire).put("max_tokens", maxTokens)
        policy?.let { payload.put("policy_version", it.revision) }
        val response = http.send(config.computerBaseUrl, "v1/agent", config.computerToken, payload,
            computer = true, certificatePin = config.computerFingerprint)
        try {
            val expectedProvider = if (profile == "hybrid" && request.role == "reviewer") "finetuned_4b" else "deepseek"
            if (response.opt("success") != true || response.opt("source") != "model" ||
                response.opt("profile") != profile || response.opt("provider") != expectedProvider ||
                response.opt("role") != request.role || response.opt("code_executed") != false) {
                throw AccessFailure("wrong_route", "电脑返回的来源与当前模式不符，请核对服务版本和模型配置")
            }
            if (policy != null && (response.optString("device_id") != policy.id ||
                response.optInt("policy_version") != policy.revision)) {
                throw AccessFailure("wrong_policy", "返回的设备授权已变化，请重新开始任务")
            }
            if (response.opt("finish_reason") != "completed") throw AccessFailure("incomplete_output", "电脑模型返回了不完整回答", true)
            val model = requiredString(response, "model")
            val meta = metadata(request.role, expectedProvider, model, requiredString(response, "request_id"), response.optJSONObject("usage"))
                .put("profile", profile)
            policy?.let { meta.put("device_id", it.id).put("policy_version", it.revision) }
            val result = AgentContract.parse(request.role, requiredString(response, "content")).put("_xh_meta", meta)
            return ModelResponse(result.toString(), "completed")
        } catch (_: JSONException) { throw AccessFailure("invalid_response", "电脑返回的结果格式无效，请核对服务版本", true) }
    }

    private fun requiredString(json: JSONObject, key: String): String =
        (json.get(key) as? String)?.takeIf { it.isNotBlank() } ?: throw JSONException("Invalid field")

    private fun metadata(role: String, provider: String, model: String, requestId: String, usage: JSONObject?): JSONObject =
        JSONObject().put("mode", config.mode.wire).put("role", role).put("provider", provider)
            .put("model", model).put("source", "model").put("request_id", requestId)
            .put("usage", sanitizedUsage(usage) ?: JSONObject.NULL).put("code_executed", false)

    private fun sanitizedUsage(usage: JSONObject?): JSONObject? {
        if (usage == null) return null
        val fields = listOf("prompt_tokens", "completion_tokens", "total_tokens")
        val result = JSONObject()
        for (field in fields) {
            val value = usage.opt(field)
            if (value !is Int && value !is Long) return null
            if ((value as Number).toLong() < 0) return null
            result.put(field, value)
        }
        return result
    }

    suspend fun capabilities(): AccessCapabilities {
        val response = http.send(config.computerBaseUrl, "v1/capabilities", config.computerToken,
            computer = true, certificatePin = config.computerFingerprint)
        if (response.opt("success") != true || response.opt("protocol") != "xiaohang-access-v1") {
            throw AccessFailure("service_version", "电脑服务版本不匹配，请使用新版电脑控制台")
        }
        try {
            return AccessCapabilities(response.getBoolean("cloud_configured"), response.getBoolean("hybrid_configured"),
                (response.opt("cloud_model") as? String), (response.opt("review_model") as? String), response.getBoolean("runner_enabled"))
        } catch (_: JSONException) { throw AccessFailure("invalid_response", "电脑配置检查返回了无效结果") }
    }

    override suspend fun execute(language: String, code: String, stdin: String): ExecutionResult {
        if (config.mode in setOf(AccessMode.BASIC, AccessMode.CUSTOM) && !config.paired) {
            throw AccessFailure("pairing_required", "编译运行需要电脑服务，请在接入设置中扫码绑定电脑。高级模式的模型调用无需绑定。")
        }
        if (config.computerBaseUrl.isBlank()) throw AccessFailure("runner_unconfigured", "请先绑定电脑并开启代码运行服务")
        val payload = JSONObject().put("language", language).put("code", code).put("stdin", stdin)
        if (config.paired) payload.put("policy_version", policyForWorkflow().revision)
        val body = http.send(config.computerBaseUrl, "v1/execute", config.computerToken,
            payload, computer = true, certificatePin = config.computerFingerprint)
        if (body.opt("success") != true) throw AccessFailure("execution_failed", "电脑未能返回运行结果")
        val limits = body.optJSONObject("limits")
        val limitDescription = buildList {
            fun value(name: String): Number? = (limits?.opt(name) as? Number)?.takeIf {
                it.toDouble().isFinite() && it.toDouble() >= 0
            }
            value("timeout_seconds")?.let { add("时间上限 $it 秒") }
            value("memory_mb")?.let { add("内存上限 $it MB") }
            value("cpu")?.let { add("CPU 上限 $it 核") }
            value("pids")?.let { add("进程及线程数上限 $it") }
            value("output_bytes_per_stream")?.let { add("每路输出上限 $it 字节") }
            if (limits?.optString("network") == "none") add("网络关闭")
        }.joinToString(" · ").ifEmpty { "未提供运行限制" }
        return ExecutionResult(body.optString("status"), body.optString("stdout"), body.optString("stderr"),
            if (body.isNull("exit_code")) null else body.getInt("exit_code"),
            limitDescription)
    }
}

object AccessClientFactory {
    /** Lazy per-workflow snapshot: changing mode later cannot mix routes within a running workflow. */
    fun create(context: Context, serviceUrl: String, serviceToken: String): ModelServiceClient = object : ModelServiceClient {
        private val delegate by lazy {
            val saved = AccessStore(context.applicationContext).load(serviceUrl)
            val config = if (saved.paired || saved.mode == AccessMode.BASIC) saved else saved.copy(computerBaseUrl = serviceUrl,
                computerToken = serviceToken.ifEmpty { saved.computerToken })
            AccessClient(config)
        }
        override suspend fun request(request: ModelRequest): ModelResponse = withContext(Dispatchers.IO) { delegate.request(request) }
        override suspend fun execute(language: String, code: String, stdin: String): ExecutionResult = withContext(Dispatchers.IO) { delegate.execute(language, code, stdin) }
    }
}
