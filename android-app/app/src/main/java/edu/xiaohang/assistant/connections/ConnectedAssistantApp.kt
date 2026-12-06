package edu.xiaohang.assistant.connections

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import edu.xiaohang.assistant.BuildConfig
import edu.xiaohang.assistant.network.ModelRequest
import edu.xiaohang.assistant.ui.AssistantApp
import edu.xiaohang.assistant.ui.AssistantViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Additive shell: keeps the teammate's navigation, workflow, history and runner screens. */
@Composable
fun ConnectedAssistantApp(model: AssistantViewModel = viewModel()) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { AccessStore(context) }
    var config by remember { mutableStateOf(AccessConfig(computerBaseUrl = model.serviceUrl)) }
    var loaded by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var sourcesOpen by remember { mutableStateOf(false) }
    LaunchedEffect(store) {
        try { config = withContext(Dispatchers.IO) { store.load(model.serviceUrl) } }
        catch (e: Exception) { loadError = e.message ?: "配置读取失败" }
        finally { loaded = true }
    }
    Column(Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp) {
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(config.mode.title, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(vertical = 12.dp))
                    Row {
                        if (model.results.any { it.raw.isNotBlank() }) TextButton(onClick = { sourcesOpen = true }) { Text("本任务来源") }
                        TextButton(onClick = { settingsOpen = true }, enabled = loaded && !model.busy && !model.actionBusy) { Text("接入设置") }
                    }
                }
                loadError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        }
        Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars)) {
            if (loaded) AssistantApp(model) else CircularProgressIndicator(Modifier.padding(24.dp))
        }
    }
    if (settingsOpen) AccessSettingsDialog(
        initial = config.copy(computerBaseUrl = model.serviceUrl,
            computerToken = model.serviceToken.ifEmpty { config.computerToken }),
        store = store,
        onDismiss = { settingsOpen = false },
        onSaved = { saved ->
            config = saved; loadError = null
            model.saveSettings(saved.computerBaseUrl, saved.computerToken)
            settingsOpen = false
        },
    )
    if (sourcesOpen) AlertDialog(onDismissRequest = { sourcesOpen = false },
        title = { Text("本任务的模型来源") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            model.results.forEach { stage ->
                Text(stage.title + if (stage.raw.isBlank()) "：尚无成功结果" else AccessAttribution.describe(stage.raw))
            }
            Text("记录来自实际响应；成功返回不表示代码已经执行或通过测试。", style = MaterialTheme.typography.bodySmall)
        } }, confirmButton = { TextButton(onClick = { sourcesOpen = false }) { Text("关闭") } })
}

object AccessAttribution {
    fun describe(raw: String): String {
        val meta = runCatching { JSONObject(raw).getJSONObject("_xh_meta") }.getOrNull()
            ?: return "\n来源：旧记录未保存模型信息"
        val mode = AccessMode.entries.firstOrNull { it.wire == meta.optString("mode") }?.title ?: "未知接入"
        return "\n来源：$mode · ${meta.optString("model", "未知模型")}"
    }
}

@Composable
private fun AccessSettingsDialog(initial: AccessConfig, store: AccessStore, onDismiss: () -> Unit,
                                 onSaved: (AccessConfig) -> Unit) {
    var mode by remember { mutableStateOf(initial.mode) }
    var base by remember { mutableStateOf(initial.apiBaseUrl) }
    var model by remember { mutableStateOf(initial.apiModel) }
    var key by remember { mutableStateOf(initial.apiKey) }
    // Never reuse another endpoint/account's catalog; retain the editable model ID.
    var availableModels by remember(base, key) { mutableStateOf(emptyList<String>()) }
    var modelListMessage by remember(base, key) { mutableStateOf("") }
    var modelListFailed by remember(base, key) { mutableStateOf(false) }
    var loadingModels by remember { mutableStateOf(false) }
    var jsonMode by remember { mutableStateOf(initial.compatibleJsonMode) }
    var computer by remember { mutableStateOf(initial.computerBaseUrl) }
    var token by remember { mutableStateOf(initial.computerToken) }
    var caps by remember { mutableStateOf<AccessCapabilities?>(null) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun snapshot() = AccessConfig(mode, base.trim(), model.trim(), key.trim(), jsonMode, computer.trim(), token.trim())
    fun runAction(action: suspend () -> String) {
        if (working) return
        working = true; failed = false; status = "正在处理…"
        scope.launch {
            try { status = action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed = true; status = e.message ?: "操作失败，请核对配置" }
            finally { working = false }
        }
    }
    fun loadModels() {
        if (working) return
        val selected = snapshot()
        working = true; loadingModels = true
        availableModels = emptyList(); modelListFailed = false
        modelListMessage = "正在获取模型列表…"
        status = ""
        scope.launch {
            try {
                availableModels = AccessClient(selected, JsonTransport(readTimeoutMillis = 15_000)).listModels()
                modelListMessage = if (availableModels.isEmpty()) "接口未返回模型，仍可手动填写 ID。"
                    else "已获取 ${availableModels.size} 个模型，点击模型框右侧箭头选择。"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                modelListFailed = true
                modelListMessage = (e.message ?: "获取模型列表失败") + "；仍可手动填写模型 ID。"
            } finally { loadingModels = false; working = false }
        }
    }
    Dialog(onDismissRequest = { if (!working) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !working, dismissOnClickOutside = !working)) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().heightIn(max = 680.dp).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("模型接入", style = MaterialTheme.typography.titleLarge)
                AccessMode.entries.forEach { option ->
                    val enabled = !working && (option != AccessMode.HYBRID || caps?.hybridConfigured == true || mode == option)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RadioButton(selected = mode == option, onClick = { mode = option; status = "" }, enabled = enabled)
                        Column(Modifier.weight(1f).padding(top = 8.dp)) {
                            Text(option.title + if (option == AccessMode.HYBRID && caps?.hybridConfigured != true) " · 待检查电脑配置" else "")
                            Text(option.description, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (mode == AccessMode.CUSTOM) {
                    ConnectionField("接口基础地址", base, { base = it }, !working, uri = true)
                    ConnectionField("API Key", key, { key = it }, !working, secret = true)
                    OutlinedButton(onClick = ::loadModels, enabled = !working && base.isNotBlank() && key.isNotBlank()) {
                        if (loadingModels) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(if (loadingModels) "正在获取…" else "获取模型列表")
                    }
                    if (modelListMessage.isNotBlank()) Text(modelListMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (modelListFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    ModelSelector(model, { model = it }, availableModels, !working)
                    Row {
                        Checkbox(jsonMode, { jsonMode = it }, enabled = !working)
                        Text("兼容站点支持 JSON 输出（可选）", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    Text("支持 OpenAI 兼容 Chat Completions。DeepSeek 官方自动采用 JSON 输出并关闭思考模式。", style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
                Text(if (mode == AccessMode.CUSTOM) "电脑运行服务（模型直连时可选）" else "电脑服务连接", style = MaterialTheme.typography.titleSmall)
                ConnectionField("电脑服务基础地址", computer, { computer = it; caps = null }, !working, uri = true)
                ConnectionField("电脑服务访问令牌", token, { token = it; caps = null }, !working, secret = true)
                Text("此处填写 C 服务地址与访问令牌。DeepSeek 密钥和 4B 地址由电脑管理。", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled = !working && computer.isNotBlank(), onClick = {
                    val selected = snapshot()
                    runAction {
                        caps = AccessClient(selected).capabilities()
                        when {
                            caps?.hybridConfigured == true -> "电脑已配置 DeepSeek 和 4B；可选择混合协作。配置检查不代表模型效果已验证。"
                            caps?.cloudConfigured == true -> "DeepSeek 已配置；4B 尚未部署，混合协作暂未开放。"
                            else -> "电脑服务可达，但尚未配置 DeepSeek 模型或密钥。"
                        }
                    }
                }) { Text("检查电脑配置") }
                Text("测试调用会发送一条简短请求，可能消耗 API 额度。", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled = !working && (mode != AccessMode.HYBRID || caps?.hybridConfigured == true), onClick = {
                    val selected = snapshot()
                    runAction {
                        selected.validate(BuildConfig.DEBUG)
                        val role = if (selected.mode == AccessMode.HYBRID) "reviewer" else "analyst"
                        val context = JSONObject().put("language", "Python").put("requirement", "输出整数 1")
                            .put("previous_stages", JSONObject().put("generator", JSONObject().put("code", "print(1)")))
                        val result = AccessClient(selected).request(ModelRequest(role, "Python", "简短验证当前阶段接口", context.toString()), 512)
                        "已收到有效的模型响应。" + AccessAttribution.describe(result.content)
                    }
                }) { Text("测试调用") }
                if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                Text("配置加密保存在本机；运行任务时不能切换来源。", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !working, onClick = onDismiss) { Text("取消") }
                    Button(enabled = !working, onClick = {
                        val selected = snapshot()
                        runAction {
                            selected.validate(BuildConfig.DEBUG)
                            if (selected.mode == AccessMode.HYBRID && caps?.hybridConfigured != true) {
                                throw AccessFailure("unverified_hybrid", "请先检查电脑配置，确认 4B 已部署")
                            }
                            withContext(Dispatchers.IO) { store.save(selected) }
                            onSaved(selected)
                            "已保存"
                        }
                    }) { Text("保存") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelSelector(value: String, update: (String) -> Unit, models: List<String>, enabled: Boolean) {
    var expanded by remember(models, enabled) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val canExpand = enabled && models.isNotEmpty()
    ExposedDropdownMenuBox(
        expanded = expanded && canExpand,
        onExpandedChange = { expanded = it && canExpand },
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = { update(it); expanded = false },
            label = { Text("模型 ID（可手动填写）") },
            supportingText = { Text("选择支持对话的模型，也可直接输入 ID。") },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryEditable, canExpand),
            enabled = enabled,
            singleLine = true,
            trailingIcon = if (models.isEmpty()) null else {
                {
                    ExposedDropdownMenuDefaults.TrailingIcon(
                        expanded = expanded,
                        modifier = Modifier.menuAnchor(MenuAnchorType.SecondaryEditable, canExpand),
                    )
                }
            },
        )
        ExposedDropdownMenu(expanded = expanded && canExpand, onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 280.dp)) {
            models.forEach { id ->
                DropdownMenuItem(text = { Text(id) }, onClick = {
                    update(id); expanded = false; focus.clearFocus()
                })
            }
        }
    }
}

@Composable
private fun ConnectionField(label: String, value: String, update: (String) -> Unit, enabled: Boolean,
                            secret: Boolean = false, uri: Boolean = false) {
    OutlinedTextField(value = value, onValueChange = update, label = { Text(label) },
        modifier = Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = when { secret -> KeyboardType.Password; uri -> KeyboardType.Uri; else -> KeyboardType.Text }))
}
