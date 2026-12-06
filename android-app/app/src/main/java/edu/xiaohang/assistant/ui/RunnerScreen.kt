package edu.xiaohang.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import edu.xiaohang.assistant.data.TaskRecord
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class CodeVersion(val label: String, val code: String)

private fun codeVersions(record: TaskRecord): List<CodeVersion> {
    val versions = mutableListOf<CodeVersion>()
    fun stage(role: String): String = try {
        val result = record.stages.lastOrNull { it.roleCode == role && it.status == "succeeded" }
        if (result == null) "" else JSONObject(result.raw).optString("code")
    } catch (_: Exception) { "" }
    stage("reviser").takeIf { it.isNotBlank() }?.let { versions.add(CodeVersion("修改版", it)) }
    stage("generator").takeIf { it.isNotBlank() }?.let { versions.add(CodeVersion("生成版", it)) }
    record.input.existingCode.takeIf { it.isNotBlank() }?.let { versions.add(CodeVersion("原始代码", it)) }
    return versions
}

@Composable
fun RunnerScreen(model: AssistantViewModel, onSettings: () -> Unit, onDebug: (String?) -> Unit) {
    var showHistory by remember { mutableStateOf(false) }
    var selectedRecord by remember { mutableStateOf<TaskRecord?>(null) }
    var pendingImport by remember { mutableStateOf<Pair<TaskRecord, CodeVersion>?>(null) }
    var confirmDebug by remember { mutableStateOf(false) }
    var compare by rememberSaveable { mutableStateOf(false) }
    var expected by rememberSaveable { mutableStateOf("") }
    var importMessage by remember { mutableStateOf("") }
    val editable = !model.actionBusy
    val canRun = !model.busy && !model.actionBusy
    fun importCode(record: TaskRecord, version: CodeVersion) {
        model.importRunnerCode(record.input.language, version.code)
        expected = ""; compare = false
        importMessage = "已导入${record.input.language}的${version.label}，可继续编辑或运行。"
    }

    PageHeader("编译与运行", "粘贴代码，或从本机历史任务导入。")
    InfoNotice("Python 可在手机本地离线运行，也可使用电脑 Docker。使用电脑运行 Python 或 C，需要先扫码绑定并开启 Docker 运行服务。")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("C", "Python").forEach { language ->
            FilterChip(selected = model.runnerLanguage == language, onClick = {
                model.runnerLanguage = language; model.clearRunnerResult(); importMessage = ""
            }, label = { Text(language) }, enabled = editable)
        }
    }
    if (model.runnerLanguage.equals("Python", ignoreCase = true)) PythonExecutionSettings(model, editable)
    OutlinedTextField(
        value = model.runnerCode,
        onValueChange = { model.runnerCode = it; model.clearRunnerResult(); importMessage = "" },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("代码") },
        placeholder = { Text("在此输入或粘贴代码") },
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        minLines = 8,
        maxLines = 16,
        enabled = editable,
    )
    SecondaryAction("从历史任务导入", onClick = { model.refreshHistory(); showHistory = true }, enabled = editable)
    if (importMessage.isNotEmpty()) Text(importMessage, color = Teal, style = MaterialTheme.typography.bodySmall)
    if (model.busy) Text("模型任务正在进行，仍可编辑或导入代码；任务结束后可运行。", color = Muted, style = MaterialTheme.typography.bodySmall)
    else if (model.actionBusy) Text("正在处理其他操作，请稍候。", color = Muted, style = MaterialTheme.typography.bodySmall)
    StudyField(value = model.runnerStdin, onValueChange = { model.runnerStdin = it; model.clearRunnerResult() }, label = "标准输入（选填）", placeholder = "输入程序运行时需要的数据", lines = 2, enabled = editable)
    ExpectedOutputInput(editable, compare, { compare = it }, expected, { expected = it })
    Text("建议尝试空输入、单个元素、负数或非法数据。", color = Muted, style = MaterialTheme.typography.bodySmall)
    PrimaryAction(if (model.actionBusy) "正在处理…" else "编译并运行", onClick = model::runStandaloneCode, enabled = canRun)
    model.runnerError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    model.runnerResult?.let { result ->
        ExecutionResultCard(result, compare, expected)
        SecondaryAction("带入结果发起调试", onClick = { confirmDebug = true }, enabled = canRun)
    }
    TextButton(onClick = onSettings) { Text("扫码绑定电脑 / 检查连接 ›") }
    Text("当前编辑内容仅保留在本次应用会话中；导入或修改不会更改历史任务。", color = Muted, style = MaterialTheme.typography.bodySmall)

    if (confirmDebug) AlertDialog(
        onDismissRequest = { confirmDebug = false },
        title = { Text("创建调试任务？") },
        text = { Text("将为当前代码和运行结果创建新任务。你可以在提交模型分析前检查和编辑反馈。") },
        confirmButton = { TextButton(onClick = { confirmDebug = false; onDebug(if (compare) expected else null) }) { Text("继续") } },
        dismissButton = { TextButton(onClick = { confirmDebug = false }) { Text("取消") } },
    )

    if (showHistory) AlertDialog(
        onDismissRequest = { showHistory = false },
        title = { Text("选择历史任务") },
        text = {
            if (model.historyLoading) Text("正在读取历史任务…")
            else if (model.historyError != null) Column {
                Text(model.historyError.orEmpty(), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = model::refreshHistory) { Text("重试") }
            }
            else Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                model.historyWarning?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (model.records.isEmpty()) Text("暂无可读取的历史任务。请先在首页提交任务，或在运行页直接粘贴代码。")
                model.records.forEach { record ->
                    val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(record.updated))
                    val hasCode = codeVersions(record).isNotEmpty()
                    TextButton(onClick = { selectedRecord = record; showHistory = false }, enabled = hasCode) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(record.title.ifBlank { record.input.requirement }, maxLines = 2)
                            Text("${record.input.language} · $date" + if (hasCode) "" else " · 暂无代码", style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showHistory = false }) { Text("关闭") } },
    )
    selectedRecord?.let { record -> AlertDialog(
        onDismissRequest = { selectedRecord = null },
        title = { Text("选择代码版本") },
        text = { Column {
            codeVersions(record).forEach { version ->
                TextButton(onClick = {
                    selectedRecord = null
                    if (model.runnerCode.isNotBlank() || model.runnerStdin.isNotBlank() || expected.isNotBlank()) pendingImport = record to version
                    else importCode(record, version)
                }) { Text(version.label) }
            }
        } },
        confirmButton = { TextButton(onClick = { selectedRecord = null }) { Text("取消") } },
    ) }
    pendingImport?.let { (record, version) -> AlertDialog(
        onDismissRequest = { pendingImport = null },
        title = { Text("替换当前代码？") },
        text = { Text("导入会替换运行页面中的代码，并清除标准输入与预期输出，不会修改历史任务。") },
        confirmButton = { TextButton(onClick = { importCode(record, version); pendingImport = null }) { Text("导入") } },
        dismissButton = { TextButton(onClick = { pendingImport = null }) { Text("取消") } },
    ) }
}
