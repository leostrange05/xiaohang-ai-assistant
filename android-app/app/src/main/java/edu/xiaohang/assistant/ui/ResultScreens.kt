package edu.xiaohang.assistant.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.xiaohang.assistant.data.TaskRecord
import edu.xiaohang.assistant.network.ExecutionResult
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun WorkspaceScreen(model: AssistantViewModel, onBack: () -> Unit, onCode: () -> Unit, onNew: () -> Unit) {
    PageHeader("任务工作区", "查看角色分工，以及每一步的实际结果。", onBack)
    val input = model.submittedInput
    if (input == null || model.results.isEmpty()) {
        InfoNotice("当前没有任务，请先创建或从历史记录打开。")
        PrimaryAction("返回新建任务", onClick = onNew)
        return
    }
    StudyCard {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Tag(input.language); Tag(if (model.busy) "进行中" else "本地任务", background = TealSoft, foreground = Teal) }
        Text(input.requirement, style = MaterialTheme.typography.titleMedium, color = Ink, fontWeight = FontWeight.SemiBold)
        Text(if (model.rememberContext) "本任务保留输入约束，调试时会一并提供给模型。" else "已清除约束和阶段记忆；历史结果仍可查看。", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
    SectionHeading("四步协作", "后续角色会接收前一阶段的有效输出")
    var selectedStage by rememberSaveable { mutableIntStateOf(0) }
    model.results.forEachIndexed { index, stage ->
        StudyCard(color = if (selectedStage == index) BlueSoft else Color.White) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NumberBadge("0${index + 1}", background = if (selectedStage == index) Blue else BlueSoft, foreground = if (selectedStage == index) Color.White else Blue)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stage.title, fontWeight = FontWeight.Bold, color = Ink)
                    val status = when (stage.status) { "running" -> "进行中"; "succeeded" -> "已完成"; "failed" -> "失败"; else -> "等待中" }
                    Text(status, color = if (stage.status == "failed") MaterialTheme.colorScheme.error else Muted, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { selectedStage = if (selectedStage == index) -1 else index }) { Text(if (selectedStage == index) "收起" else "查看") }
            }
            if (selectedStage == index) {
                val versionDescription = when (stage.roleCode) {
                    "generator" -> if (input.existingCode.isNotBlank()) "从原始代码到生成版" else "根据题目要求产出生成版"
                    "reviewer" -> "审查对象为生成版"
                    "reviser" -> "从生成版到修改版，依据审查意见"
                    else -> null
                }
                versionDescription?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
                Text(stage.content.ifBlank { "等待前一阶段完成。" }, color = Ink, style = MaterialTheme.typography.bodyMedium, lineHeight = 22.sp)
            }
        }
    }
    model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (model.results.any { it.status == "failed" }) {
        model.results.firstOrNull { it.status == "failed" }?.let { stage ->
            Text("${stage.title}失败：${stage.content}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        if (model.rememberContext) SecondaryAction("重试失败阶段", onClick = model::retryFailed, enabled = !model.busy && !model.actionBusy)
        else Text("上下文已清除，请重新提交任务以继续分析。", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
    PrimaryAction("查看代码与讲解  →", onClick = onCode, enabled = model.currentCode().isNotBlank() || input.existingCode.isNotBlank())
    SecondaryAction("返回编辑输入", onClick = onNew)
    var confirmClear by remember { mutableStateOf(false) }
    if (model.rememberContext) TextButton(onClick = { confirmClear = true }, enabled = !model.busy && !model.actionBusy) { Text("清除本任务的约束记忆") }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("清除约束记忆？") },
        text = { Text("后续调试不再传入约束、阶段结果和之前的调试轮次；当前题目和代码仍会发送，现有结果和对话记录仍可查看。") },
        confirmButton = { TextButton(onClick = { model.clearMemory(); confirmClear = false }) { Text("清除") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
    )
}

private fun stageCode(model: AssistantViewModel, role: String): String = try {
    val stage = model.results.lastOrNull { it.status == "succeeded" && it.roleCode == role }
    if (stage == null) "" else JSONObject(stage.raw).optString("code")
} catch (_: Exception) { "" }

@Composable
fun CodeScreen(model: AssistantViewModel, onBack: () -> Unit, onDebug: (String, String, ExecutionResult?, String, String?) -> Unit) {
    PageHeader("代码与讲解", "查看模型生成的代码、解释和修改结果。", onBack)
    val input = model.submittedInput ?: return
    InfoNotice("模型内容可能有误；代码仅在你主动点击后才会运行。Python 支持本机或电脑运行；C 使用电脑服务。")
    val explanation = model.results.firstOrNull { it.roleCode == "generator" && it.status == "succeeded" }?.content
    if (!explanation.isNullOrBlank()) StudyCard {
        Tag(if (input.existingCode.isNotBlank()) "原始代码 → 生成版" else "生成思路", background = TealSoft, foreground = Teal)
        Text(explanation, color = Ink, lineHeight = 23.sp)
    }
    val generated = stageCode(model, "generator")
    val revised = stageCode(model, "reviser")
    val revisionNotes = model.results.lastOrNull { it.roleCode == "reviser" && it.status == "succeeded" }?.content
    if (!revisionNotes.isNullOrBlank()) StudyCard {
        Tag("生成版 → 修改版")
        Text(revisionNotes, color = Ink, lineHeight = 22.sp)
    }
    var selectedCode by rememberSaveable { mutableStateOf(if (revised.isNotBlank()) "revised" else if (generated.isNotBlank()) "generated" else "original") }
    var codeVisible by rememberSaveable { mutableStateOf(!input.showThoughtFirst) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (revised.isNotBlank()) FilterChip(selected = selectedCode == "revised", onClick = { selectedCode = "revised"; model.clearExecutionResult() }, label = { Text("修改版") }, enabled = !model.actionBusy)
        if (generated.isNotBlank()) FilterChip(selected = selectedCode == "generated", onClick = { selectedCode = "generated"; model.clearExecutionResult() }, label = { Text("生成版") }, enabled = !model.actionBusy)
        if (input.existingCode.isNotBlank()) FilterChip(selected = selectedCode == "original", onClick = { selectedCode = "original"; model.clearExecutionResult() }, label = { Text("原始代码") }, enabled = !model.actionBusy)
    }
    val code = when (selectedCode) { "original" -> input.existingCode; "generated" -> generated; else -> revised }
    val codeLabel = when (selectedCode) { "original" -> "原始代码"; "generated" -> "生成版"; else -> "修改版" }
    var showComparison by rememberSaveable { mutableStateOf(false) }
    if (generated.isNotBlank() && revised.isNotBlank()) {
        TextButton(onClick = { showComparison = !showComparison }) { Text(if (showComparison) "收起版本对照" else "对照生成版与修改版") }
        if (showComparison) {
            listOf("生成版" to generated, "修改版" to revised).forEach { (name, contents) ->
                StudyCard {
                    Tag(name)
                    CodeViewer(contents, input.language)
                }
            }
            Text("请结合上方“生成版 → 修改版”的说明核对这两个版本。", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    val clipboard = LocalClipboardManager.current
    StudyCard(color = Color(0xFF17283F)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column { Text("代码 · ${input.language}", color = Color.White, fontWeight = FontWeight.SemiBold); Text("复制后请自行检查", color = Color(0xFFB4C6E6), style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = { codeVisible = !codeVisible }) { Text(if (codeVisible) "收起" else "展开", color = Color(0xFFBFD0FF)) }
        }
        if (codeVisible) {
            CodeViewer(code, input.language, dark = true)
            TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) { Text("复制代码", color = Color(0xFFBFD0FF)) }
        } else Text("代码已折叠，点击“展开”查看。", color = Color(0xFFB4C6E6), style = MaterialTheme.typography.bodySmall)
    }
    SectionHeading("隔离编译与运行", if (input.language.equals("Python", ignoreCase = true)) "Python 按当前设置和兼容情况运行" else "C 需服务端启动 Docker 并准备隔离镜像")
    if (input.language.equals("Python", ignoreCase = true)) PythonExecutionSettings(model, !model.actionBusy)
    StudyField(value = model.executionStdin, onValueChange = { model.executionStdin = it; model.clearExecutionResult() }, label = "标准输入（选填）", placeholder = "为示例程序提供输入", lines = 2, enabled = !model.actionBusy)
    Text("标准输入请在运行前一次填好；运行中不能交互输入。", color = Muted, style = MaterialTheme.typography.bodySmall)
    var compare by rememberSaveable { mutableStateOf(false) }
    var expected by rememberSaveable { mutableStateOf("") }
    ExpectedOutputInput(!model.actionBusy, compare, { compare = it }, expected, { expected = it })
    Text("边界测试：尝试空输入、单个元素、负数或无效数据。", color = Muted, style = MaterialTheme.typography.bodySmall)
    SecondaryAction(if (model.actionBusy) "正在处理…" else "在隔离环境运行当前代码", onClick = { model.executeCode(code) }, enabled = !model.busy && !model.actionBusy && code.isNotBlank())
    if (model.runningExecution != null) SecondaryAction(if (model.stoppingExecution) "正在停止…" else if (model.executionLocation == "remote") "停止等待电脑结果" else "停止运行", onClick = model::stopExecution, enabled = !model.stoppingExecution)
    model.executionResult?.takeIf { model.executedCode == code && model.executedStdin == model.executionStdin }?.let { result ->
        ExecutionResultCard(result, compare, expected)
        SecondaryAction("带入运行结果并调试", onClick = { onDebug(code, codeLabel, result, model.executionStdin, if (compare) expected else null) }, enabled = !model.busy && !model.actionBusy)
    }
    model.actionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    PrimaryAction("针对当前版本提问  →", onClick = { onDebug(code, codeLabel, null, "", null) }, enabled = !model.busy && !model.actionBusy && code.isNotBlank())
}

@Composable
fun DebugScreen(model: AssistantViewModel, onBack: () -> Unit) {
    PageHeader("调试对话", "结合当前任务，多次反馈报错或测试结果。", onBack)
    Text("当前分析代码：${model.debugCodeLabel.ifBlank { "任务最新代码" }}", color = Muted, style = MaterialTheme.typography.bodySmall)
    InfoNotice(if (model.rememberContext) "后续分析会参考任务约束及最近 10 轮成功的调试对话；模型建议不代表已实际验证。" else "约束记忆已清除，历史对话仍可查看，但不会传入后续请求。")
    if (model.debugConversation.isEmpty()) {
        StudyCard { Text("从一次报错开始", fontWeight = FontWeight.Bold, color = Ink); Text("粘贴编译报错、运行结果或你想追问的问题。", color = Muted) }
    } else {
        SectionHeading("对话记录", "保存在当前任务中，失败的请求不会进入模型上下文")
        model.debugConversation.forEach { turn ->
            StudyCard(color = BlueSoft) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("我", fontWeight = FontWeight.Bold, color = Blue)
                    if (turn.createdAt > 0) Text(SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(turn.createdAt)), color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                Text(turn.feedback, color = Ink, lineHeight = 22.sp)
                if (turn.code.isNotBlank()) {
                    var showCode by remember(turn) { mutableStateOf(false) }
                    TextButton(onClick = { showCode = !showCode }) { Text("${turn.codeLabel.ifBlank { "分析代码" }} · ${if (showCode) "收起" else "查看"}") }
                    if (showCode) CodeViewer(turn.code, model.submittedInput?.language.orEmpty())
                }
            }
            StudyCard {
                Text(when (turn.status) { "running" -> "助手 · 正在分析"; "failed" -> "助手 · 分析失败"; else -> "助手 · 调试建议" }, fontWeight = FontWeight.Bold, color = if (turn.status == "failed") MaterialTheme.colorScheme.error else Teal)
                Text(if (turn.status == "running") "正在等待模型返回…" else turn.answer, color = Ink, lineHeight = 22.sp)
            }
        }
    }
    SectionHeading("继续反馈", "可直接粘贴报错、测试输入或实际输出")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("解释报错" to "请解释当前代码和报错产生的原因，引用具体位置。", "检查边界" to "请检查当前代码的边界情况，并给出可验证的输入。", "分步提示" to "请先只给出下一步思路提示和验证方法，不要直接给出完整答案。", "再给提示" to "请结合之前的讨论再给一个更具体的提示，不要直接给出完整答案。", "解释代码" to "请解释当前代码的关键步骤和所用知识点。").forEach { (label, prompt) ->
            FilterChip(selected = false, onClick = { model.feedback = listOf(model.feedback.takeIf { it.isNotBlank() }, prompt).filterNotNull().joinToString("\n\n").take(8000) }, label = { Text(label) }, enabled = !model.actionBusy)
        }
    }
    Text("分步提示会发送给模型，实际答复取决于模型能力。", color = Muted, style = MaterialTheme.typography.bodySmall)
    StudyField(value = model.feedback, onValueChange = { model.feedback = it }, label = "报错或测试结果", placeholder = "例如：ZeroDivisionError: division by zero", lines = 3, enabled = !model.actionBusy)
    PrimaryAction(if (model.actionBusy) "正在分析…" else "发送反馈", onClick = model::requestDebug, enabled = !model.busy && !model.actionBusy)
    model.actionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
fun HistoryScreen(model: AssistantViewModel, onOpen: (TaskRecord) -> Unit, onNew: () -> Unit) {
    PageHeader("历史任务", "任务记录保存在当前设备。")
    LaunchedEffect(Unit) { model.refreshHistory() }
    var toDelete by remember { mutableStateOf<TaskRecord?>(null) }
    var toRename by remember { mutableStateOf<TaskRecord?>(null) }
    var titleDraft by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("全部") }
    StudyField(query, { query = it }, "搜索题目或代码", "输入关键字", 1)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("全部", "C", "Python").forEach { language ->
            FilterChip(selected = filter == language, onClick = { filter = language }, label = { Text(language) })
        }
    }
    val found = model.records.filter { record ->
        (filter == "全部" || record.input.language == filter) &&
            (query.isBlank() || record.title.contains(query.trim(), ignoreCase = true) || record.input.requirement.contains(query.trim(), ignoreCase = true) ||
                record.input.existingCode.contains(query.trim(), ignoreCase = true) ||
                record.stages.any { it.raw.contains(query.trim(), ignoreCase = true) })
    }
    if (model.historyLoading) Text("正在读取历史任务…", color = Muted)
    else if (model.historyError != null) {
        Text(model.historyError.orEmpty(), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = model::refreshHistory) { Text("重试") }
    } else if (model.records.isEmpty()) {
        StudyCard { Text("还没有任务记录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); Text("从一个 C 或 Python 编程问题开始。", color = Muted) }
        PrimaryAction("开始新任务", onClick = onNew)
    }
    model.historyWarning?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    if (model.records.isNotEmpty() && found.isEmpty()) Text("没有符合条件的任务。", color = Muted)
    found.forEach { record ->
        StudyCard {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tag(record.input.language)
                Tag(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(record.updated)), background = TealSoft, foreground = Teal)
            }
            Text(record.title.ifBlank { record.input.requirement }, fontWeight = FontWeight.SemiBold)
            if (record.title.isNotBlank()) Text(record.input.requirement, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            Row {
                TextButton(onClick = { onOpen(record) }, enabled = !model.busy && !model.actionBusy) { Text("打开") }
                TextButton(onClick = { titleDraft = record.title; toRename = record }, enabled = !model.busy && !model.actionBusy) { Text("重命名") }
                TextButton(onClick = { toDelete = record }, enabled = !model.busy && !model.actionBusy) { Text("删除") }
            }
        }
    }
    toDelete?.let { record -> AlertDialog(
        onDismissRequest = { toDelete = null }, title = { Text("删除任务？") }, text = { Text("将删除此设备上的任务记录。") },
        confirmButton = { TextButton(onClick = { model.deleteRecord(record); toDelete = null }) { Text("删除") } },
        dismissButton = { TextButton(onClick = { toDelete = null }) { Text("取消") } },
    ) }
    toRename?.let { record -> AlertDialog(
        onDismissRequest = { toRename = null }, title = { Text("重命名任务") },
        text = { OutlinedTextField(value = titleDraft, onValueChange = { titleDraft = it.take(80) }, label = { Text("标题（留空显示题目）") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { model.renameRecord(record, titleDraft); toRename = null }) { Text("保存") } },
        dismissButton = { TextButton(onClick = { toRename = null }) { Text("取消") } },
    ) }
}

@Composable
fun SettingsScreen(model: AssistantViewModel) {
    PageHeader("服务与设置", "配置连接地址，模型密钥只保留在服务端。")
    var url by rememberSaveable(model.serviceUrl) { mutableStateOf(model.serviceUrl) }
    var token by remember { mutableStateOf(model.serviceToken) }
    var saved by remember { mutableStateOf(false) }
    StudyField(value = url, onValueChange = { url = it; saved = false }, label = "服务根地址", placeholder = "例如 http://10.0.2.2:8765", lines = 1)
    androidx.compose.material3.OutlinedTextField(value = token, onValueChange = { token = it; saved = false }, modifier = Modifier.fillMaxWidth(), label = { Text("服务访问令牌（可选）") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
    PrimaryAction("保存设置", onClick = { model.saveSettings(url, token); saved = true })
    if (saved) Text("服务地址已保存；访问令牌仅保留至应用退出。", color = Teal)
    StudyCard {
        Text("连接说明", fontWeight = FontWeight.Bold)
        Text("模拟器调试可使用 10.0.2.2 访问本机服务；也可在 adb reverse 端口转发后使用 127.0.0.1。其他地址需要 HTTPS。请勿把模型 API 密钥填入应用。", color = Muted, lineHeight = 22.sp)
    }
}
