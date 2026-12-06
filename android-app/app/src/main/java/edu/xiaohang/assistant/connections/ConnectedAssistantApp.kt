package edu.xiaohang.assistant.connections

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import edu.xiaohang.assistant.BuildConfig
import edu.xiaohang.assistant.network.ModelRequest
import edu.xiaohang.assistant.ui.AssistantApp
import edu.xiaohang.assistant.ui.AssistantViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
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
                if (model.busy || model.actionBusy) Text("当前任务正在处理；完成后可调整接入设置。", style = MaterialTheme.typography.bodySmall)
                model.storageError?.let { message ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(message, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = model::dismissStorageError) { Text("知道了") }
                    }
                }
            }
        }
        Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars)) {
            if (loaded) AssistantApp(model,
                connectionSettings = { ConnectionSummary(config, !model.busy && !model.actionBusy) { settingsOpen = true } },
                onConnectionSettings = { if (!model.busy && !model.actionBusy) settingsOpen = true },
            ) else CircularProgressIndicator(Modifier.padding(24.dp))
        }
    }
    if (settingsOpen && loaded) AccessSettingsDialog(
        initial = config,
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

@Composable
private fun ConnectionSummary(config: AccessConfig, enabled: Boolean, onOpen: () -> Unit) {
    Text("使用模式与连接", style = MaterialTheme.typography.headlineSmall)
    Text(config.mode.title, style = MaterialTheme.typography.titleMedium)
    if (config.mode == AccessMode.CUSTOM) {
        Text("模型请求由手机直接发送，使用你自己的 API。")
        Text(config.apiModel.ifBlank { "尚未选择模型" })
    } else {
        Text(if (config.paired) "已绑定：${config.deviceName}" else "尚未绑定电脑，扫码即可连接。")
        Text("模型方案与调用额度由电脑管理员分配，手机无需填写模型密钥。")
    }
    Text("编译运行代码需要已绑定的电脑开启隔离运行服务。", style = MaterialTheme.typography.bodySmall)
    Button(onClick = onOpen, enabled = enabled) { Text("接入设置 / 扫码绑定") }
    Text("数据与权限", style = MaterialTheme.typography.titleMedium)
    Text("相机权限只在扫码绑定时申请；拒绝后仍可粘贴配对文本。任务、代码和调试反馈在请求时会发送至所选服务，请勿输入密钥或不愿发送的个人信息。", style = MaterialTheme.typography.bodySmall)
    Text("任务历史存储在本机，可在历史页面删除；接入凭据加密保存在本机，不随应用备份。服务端的数据保留方式取决于服务提供方。", style = MaterialTheme.typography.bodySmall)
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
    val context = LocalContext.current
    var mode by rememberSaveable { mutableStateOf(if (initial.mode == AccessMode.CUSTOM) AccessMode.CUSTOM else AccessMode.BASIC) }
    var base by remember { mutableStateOf(initial.apiBaseUrl) }
    var model by remember { mutableStateOf(initial.apiModel) }
    var key by remember { mutableStateOf(initial.apiKey) }
    // Never reuse another endpoint/account's catalog; retain the editable model ID.
    var availableModels by remember(base, key) { mutableStateOf(emptyList<String>()) }
    var modelListMessage by remember(base, key) { mutableStateOf("") }
    var modelListFailed by remember(base, key) { mutableStateOf(false) }
    var loadingModels by remember { mutableStateOf(false) }
    var jsonMode by remember { mutableStateOf(initial.compatibleJsonMode) }
    var binding by remember { mutableStateOf(initial) }
    var deviceName by rememberSaveable { mutableStateOf(initial.deviceName.ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}".take(60) }) }
    var policy by remember { mutableStateOf<DevicePolicy?>(null) }
    var pasteOpen by remember { mutableStateOf(false) }
    var pairingText by remember { mutableStateOf("") }
    var cameraNotice by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun snapshot() = binding.copy(mode = mode, apiBaseUrl = base.trim(), apiModel = model.trim(),
        apiKey = key.trim(), compatibleJsonMode = jsonMode)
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
    fun pair(text: String) {
        val previous = snapshot()
        runAction {
            val saved = PairingClient().pair(text, deviceName, previous)
            // A pairing code is one-use: persist credentials before dismissing the dialog.
            withContext(Dispatchers.IO + NonCancellable) { store.save(saved) }
            binding = saved; pairingText = ""
            onSaved(saved)
            "已绑定电脑。模型方案由电脑管理员分配。"
        }
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (contents != null) pair(contents)
        else cameraNotice = "未获取配对码；可重新扫码，或粘贴电脑上的配对文本。"
    }
    fun launchScanner() {
        try {
            scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("扫描自己信任的电脑控制台中的配对码")
                .setBeepEnabled(false).setOrientationLocked(false))
        } catch (_: Exception) {
            cameraNotice = "无法打开相机，请使用“粘贴配对文本”绑定。"
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchScanner()
        else cameraNotice = "未获得相机权限，可粘贴配对文本；如需扫码，请在系统设置中允许相机权限。"
    }
    LaunchedEffect(binding.deviceId) {
        if (binding.paired) {
            try { policy = AccessClient(binding).devicePolicy() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed = true; status = e.message ?: "暂时无法读取电脑授权" }
        }
    }
    Dialog(onDismissRequest = { if (!working) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !working, dismissOnClickOutside = !working)) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().heightIn(max = 680.dp).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("使用模式", style = MaterialTheme.typography.titleLarge)
                listOf(AccessMode.BASIC, AccessMode.CUSTOM).forEach { option ->
                    val enabled = !working
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RadioButton(selected = mode == option, onClick = { mode = option; status = "" }, enabled = enabled)
                        Column(Modifier.weight(1f).padding(top = 8.dp)) {
                            Text(option.title)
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
                Text(if (mode == AccessMode.CUSTOM) "绑定电脑（仅运行代码时需要）" else "电脑授权", style = MaterialTheme.typography.titleSmall)
                if (binding.paired) {
                    Text("已绑定：${binding.deviceName}")
                    Text(binding.computerBaseUrl, style = MaterialTheme.typography.bodySmall)
                    policy?.let {
                        Text("管理员分配：${it.title}")
                        Text("已用 ${it.used} / ${it.quota} 次" + if (it.configured) "" else " · 电脑模型尚未配置完成",
                            style = MaterialTheme.typography.bodySmall)
                    }
                } else Text(if (mode == AccessMode.BASIC) "连接同一热点后，扫描电脑控制台中的配对码。" else "模型 API 直接从手机调用，无需绑定电脑。", style = MaterialTheme.typography.bodySmall)
                ConnectionField("这台手机的名称", deviceName, { deviceName = it.take(60) }, !working)
                Text("扫码时才会申请相机权限；也可以不授权，直接粘贴配对文本。", style = MaterialTheme.typography.bodySmall)
                Button(enabled = !working && deviceName.isNotBlank(), onClick = {
                    cameraNotice = null
                    when {
                        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) -> {
                            cameraNotice = "此设备没有可用相机，请使用“粘贴配对文本”绑定。"
                        }
                        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> launchScanner()
                        else -> cameraPermission.launch(Manifest.permission.CAMERA)
                    }
                }) { Text(if (binding.paired) "重新扫码绑定" else "扫码绑定电脑") }
                cameraNotice?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                TextButton(enabled = !working, onClick = { pasteOpen = !pasteOpen }) { Text("无法扫码？粘贴配对文本") }
                if (pasteOpen) {
                    OutlinedTextField(pairingText, { pairingText = it.take(8192) }, label = { Text("电脑控制台复制的配对文本") },
                        modifier = Modifier.fillMaxWidth(), enabled = !working, maxLines = 3)
                    OutlinedButton(enabled = !working && pairingText.isNotBlank(), onClick = { pair(pairingText) }) { Text("确认绑定") }
                }
                OutlinedButton(enabled = !working && binding.paired, onClick = {
                    runAction {
                        policy = AccessClient(binding).devicePolicy()
                        "连接正常，授权已刷新。模型方案由电脑管理员决定。"
                    }
                }) { Text("刷新授权 / 检查连接") }
                Text("测试调用会发送一条简短请求，可能消耗 API 额度。", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled = !working && (mode == AccessMode.CUSTOM || binding.paired), onClick = {
                    val selected = snapshot()
                    runAction {
                        selected.validate(BuildConfig.DEBUG)
                        val role = if (selected.mode == AccessMode.BASIC && policy?.profile == "hybrid") "reviewer" else "analyst"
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
