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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
                    Text("${stage.role} · $status", color = if (stage.status == "failed") MaterialTheme.colorScheme.error else Muted, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { selectedStage = if (selectedStage == index) -1 else index }) { Text(if (selectedStage == index) "收起" else "查看") }
            }
            if (selectedStage == index) Text(stage.content.ifBlank { "等待前一阶段完成。" }, color = Ink, style = MaterialTheme.typography.bodyMedium, lineHeight = 22.sp)
        }
    }
    model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (model.results.any { it.status == "failed" }) {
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
fun CodeScreen(model: AssistantViewModel, onBack: () -> Unit, onDebug: () -> Unit) {
    PageHeader("代码与讲解", "查看模型生成的代码、解释和修改结果。", onBack)
    val input = model.submittedInput ?: return
    InfoNotice("模型内容可能有误；仅在你主动点击后才会提交代码至隔离环境。")
    val explanation = model.results.firstOrNull { it.roleCode == "generator" && it.status == "succeeded" }?.content
    if (!explanation.isNullOrBlank()) StudyCard { Tag("生成思路", background = TealSoft, foreground = Teal); Text(explanation, color = Ink, lineHeight = 23.sp) }
    val generated = stageCode(model, "generator")
    val revised = stageCode(model, "reviser")
    var selectedCode by rememberSaveable { mutableStateOf(if (revised.isNotBlank()) "revised" else if (generated.isNotBlank()) "generated" else "original") }
    var codeVisible by rememberSaveable { mutableStateOf(!input.showThoughtFirst) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (revised.isNotBlank()) FilterChip(selected = selectedCode == "revised", onClick = { selectedCode = "revised"; model.clearExecutionResult() }, label = { Text("修改版") }, enabled = !model.actionBusy)
        if (generated.isNotBlank()) FilterChip(selected = selectedCode == "generated", onClick = { selectedCode = "generated"; model.clearExecutionResult() }, label = { Text("生成版") }, enabled = !model.actionBusy)
        if (input.existingCode.isNotBlank()) FilterChip(selected = selectedCode == "original", onClick = { selectedCode = "original"; model.clearExecutionResult() }, label = { Text("原始代码") }, enabled = !model.actionBusy)
    }
    val code = when (selectedCode) { "original" -> input.existingCode; "generated" -> generated; else -> revised }
    val clipboard = LocalClipboardManager.current
    StudyCard(color = Color(0xFF17283F)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column { Text("代码 · ${input.language}", color = Color.White, fontWeight = FontWeight.SemiBold); Text("复制后请自行检查", color = Color(0xFFB4C6E6), style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = { codeVisible = !codeVisible }) { Text(if (codeVisible) "收起" else "展开", color = Color(0xFFBFD0FF)) }
        }
        if (codeVisible) {
            Text(code, modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), color = Color(0xFFE7EFFD), fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 21.sp, softWrap = false)
            TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) { Text("复制代码", color = Color(0xFFBFD0FF)) }
        } else Text("代码已折叠，点击“展开”查看。", color = Color(0xFFB4C6E6), style = MaterialTheme.typography.bodySmall)
    }
    SectionHeading("隔离编译与运行", "需服务端启动 Docker 并准备隔离镜像")
    StudyField(value = model.executionStdin, onValueChange = { model.executionStdin = it; model.clearExecutionResult() }, label = "标准输入（选填）", placeholder = "为示例程序提供输入", lines = 2, enabled = !model.actionBusy)
    SecondaryAction(if (model.actionBusy) "正在处理…" else "在隔离环境运行当前代码", onClick = { model.executeCode(code) }, enabled = !model.busy && !model.actionBusy && code.isNotBlank())
    model.executionResult?.let { result ->
        StudyCard {
            Text(when (result.status) { "timeout" -> "执行超时"; "output_limit" -> "输出超出限制"; else -> "执行结束 · 退出码 ${result.exitCode}" }, fontWeight = FontWeight.Bold)
            Text("标准输出：\n${result.stdout.ifBlank { "（空）" }}", fontFamily = FontFamily.Monospace)
            if (result.stderr.isNotBlank()) Text("错误输出：\n${result.stderr}", fontFamily = FontFamily.Monospace)
            Text(result.limits, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
    model.actionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    PrimaryAction("打开报错反馈  →", onClick = onDebug)
}

@Composable
fun DebugScreen(model: AssistantViewModel, onBack: () -> Unit) {
    PageHeader("调试对话", "结合当前任务，多次反馈报错或测试结果。", onBack)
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
            }
            StudyCard {
                Text(when (turn.status) { "running" -> "助手 · 正在分析"; "failed" -> "助手 · 分析失败"; else -> "助手 · 调试建议" }, fontWeight = FontWeight.Bold, color = if (turn.status == "failed") MaterialTheme.colorScheme.error else Teal)
                Text(if (turn.status == "running") "正在等待模型返回…" else turn.answer, color = Ink, lineHeight = 22.sp)
            }
        }
    }
    SectionHeading("继续反馈", "可直接粘贴报错、测试输入或实际输出")
    StudyField(value = model.feedback, onValueChange = { model.feedback = it }, label = "报错或测试结果", placeholder = "例如：ZeroDivisionError: division by zero", lines = 3, enabled = !model.actionBusy)
    PrimaryAction(if (model.actionBusy) "正在分析…" else "发送反馈", onClick = model::requestDebug, enabled = !model.busy && !model.actionBusy)
    model.actionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
fun HistoryScreen(model: AssistantViewModel, onOpen: (TaskRecord) -> Unit, onNew: () -> Unit) {
    PageHeader("历史任务", "任务记录保存在当前设备。")
    var toDelete by remember { mutableStateOf<TaskRecord?>(null) }
    if (model.records.isEmpty()) {
        StudyCard { Text("还没有任务记录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); Text("从一个 C 或 Python 编程问题开始。", color = Muted) }
        PrimaryAction("开始新任务", onClick = onNew)
    }
    model.records.forEach { record ->
        StudyCard {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tag(record.input.language)
                Tag(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(record.updated)), background = TealSoft, foreground = Teal)
            }
            Text(record.input.requirement, fontWeight = FontWeight.SemiBold)
            Row {
                TextButton(onClick = { onOpen(record) }, enabled = !model.busy && !model.actionBusy) { Text("打开") }
                TextButton(onClick = { toDelete = record }, enabled = !model.busy && !model.actionBusy) { Text("删除") }
            }
        }
    }
    toDelete?.let { record -> AlertDialog(
        onDismissRequest = { toDelete = null }, title = { Text("删除任务？") }, text = { Text("将删除此设备上的任务记录。") },
        confirmButton = { TextButton(onClick = { model.deleteRecord(record); toDelete = null }) { Text("删除") } },
        dismissButton = { TextButton(onClick = { toDelete = null }) { Text("取消") } },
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
