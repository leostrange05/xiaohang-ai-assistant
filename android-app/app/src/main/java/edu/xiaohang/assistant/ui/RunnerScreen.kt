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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
    var confirmClear by remember { mutableStateOf(false) }
    var importMessage by remember { mutableStateOf("") }
    val editable = !model.actionBusy
    val canRun = !model.busy && !model.actionBusy
    fun importCode(record: TaskRecord, version: CodeVersion) {
        model.importRunnerCode(record.input.language, version.code)
        importMessage = "已导入${record.input.language}的${version.label}，可继续编辑或运行。"
    }

    PageHeader("编译与运行", "粘贴代码，或从本机历史任务导入。")
    InfoNotice("Python 支持本机或电脑隔离运行；C 需绑定电脑并开启 Docker。代码和输入仅在你点击运行后提交到所用的执行环境。")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("C", "Python").forEach { language ->
            FilterChip(selected = model.runnerLanguage == language, onClick = {
                model.runnerLanguage = language; model.clearRunnerResult(); importMessage = ""
            }, label = { Text(language) }, enabled = editable)
        }
    }
    if (model.runnerLanguage.equals("Python", ignoreCase = true)) PythonExecutionSettings(model, editable)
    CodeEditor(model.runnerCode, { model.runnerCode = it; model.clearRunnerResult(); importMessage = "" },
        model.runnerLanguage, "代码", editable)
    SecondaryAction("从历史任务导入", onClick = { model.refreshHistory(); showHistory = true }, enabled = editable)
    if (importMessage.isNotEmpty()) Text(importMessage, color = Teal, style = MaterialTheme.typography.bodySmall)
    if (model.busy) Text("模型任务正在进行，仍可编辑或导入代码；任务结束后可运行。", color = Muted, style = MaterialTheme.typography.bodySmall)
    else if (model.actionBusy) Text(if (model.executionLocation == "local") "正在初始化或运行本机 Python…" else "正在等待电脑或其他操作…", color = Muted, style = MaterialTheme.typography.bodySmall)
    StudyField(value = model.runnerStdin, onValueChange = { model.runnerStdin = it; model.clearRunnerResult() }, label = "标准输入（选填）", placeholder = "输入程序运行时需要的数据", lines = 2, enabled = editable)
    Text("标准输入请在运行前一次填好；运行中不能交互输入。", color = Muted, style = MaterialTheme.typography.bodySmall)
    ExpectedOutputInput(editable, model.runnerCompare, { model.runnerCompare = it }, model.runnerExpected, { model.runnerExpected = it })
    Text("建议尝试空输入、单个元素、负数或非法数据。", color = Muted, style = MaterialTheme.typography.bodySmall)
    PrimaryAction(if (model.actionBusy) "正在处理…" else "编译并运行", onClick = model::runStandaloneCode, enabled = canRun)
    if (model.runningExecution != null) SecondaryAction(if (model.stoppingExecution) "正在停止…" else if (model.executionLocation == "remote") "停止等待电脑结果" else "停止运行", onClick = model::stopExecution, enabled = !model.stoppingExecution)
    model.runnerError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    model.runnerResult?.let { result ->
        ExecutionResultCard(result, model.runnerCompare, model.runnerExpected)
        SecondaryAction("带入结果发起调试", onClick = { confirmDebug = true }, enabled = canRun)
    }
    TextButton(onClick = onSettings) { Text("扫码绑定电脑 / 检查连接 ›") }
    Text("代码、输入与预期输出自动保存在本机；导入或修改不会更改历史任务。", color = Muted, style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { confirmClear = true }, enabled = editable && (model.runnerCode.isNotEmpty() || model.runnerStdin.isNotEmpty() || model.runnerExpected.isNotEmpty())) { Text("清空运行草稿") }

    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("清空运行草稿？") },
        text = { Text("将清空本机保存的代码、输入和预期输出，不会删除历史任务。") },
        confirmButton = { TextButton(onClick = { model.clearRunnerDraft(); confirmClear = false }) { Text("清空") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })

    if (confirmDebug) AlertDialog(
        onDismissRequest = { confirmDebug = false },
        title = { Text("创建调试任务？") },
        text = { Text("将为当前代码和运行结果创建新任务，并替换当前任务表单草稿；已保存的历史任务不受影响。提交模型分析前可编辑反馈。") },
        confirmButton = { TextButton(onClick = { confirmDebug = false; onDebug(if (model.runnerCompare) model.runnerExpected else null) }) { Text("继续") } },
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
                    if (model.runnerCode.isNotBlank() || model.runnerStdin.isNotBlank() || model.runnerExpected.isNotBlank()) pendingImport = record to version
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
