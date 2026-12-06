package edu.xiaohang.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import edu.xiaohang.assistant.python.PythonLimits

@Composable
fun PythonExecutionSettings(model: AssistantViewModel, enabled: Boolean) {
    Text("Python 运行位置", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = !model.pythonRunsOnComputer, enabled = enabled,
            onClick = { model.savePythonExecutionTarget(false) }, label = { Text("手机本地优先") })
        FilterChip(selected = model.pythonRunsOnComputer, enabled = enabled,
            onClick = { model.savePythonExecutionTarget(true) }, label = { Text("电脑 Docker") })
    }
    val issue = model.pythonLocalIssue
    InfoNotice(if (model.pythonRunsOnComputer)
        "已选择电脑运行：代码和输入将发送到已绑定的电脑，由电脑隔离运行并使用电脑端限制和 Python 版本。请开启电脑服务和 Docker。"
    else if (issue == null)
        "已通过本机隔离条件检查。首次初始化若失败，将代码和输入发送到已绑定的电脑隔离运行，使用电脑端限制和 Python 版本。"
    else "$issue。运行 Python 将发送代码和输入到已绑定的电脑，由电脑隔离运行并使用电脑端限制和 Python 版本；请先开启电脑服务和 Docker。")
    Text(model.pythonPlatformDescription, color = Muted, style = MaterialTheme.typography.bodySmall)
    if (!model.pythonRunsOnComputer && issue != null) TextButton(onClick = model::refreshPythonSupport, enabled = enabled) { Text("重新检测本机运行条件") }
    if (!model.pythonRunsOnComputer) PythonLimitsSetting(model, enabled)
}

@Composable
private fun PythonLimitsSetting(model: AssistantViewModel, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }, enabled = enabled) {
        Text("Python 运行限制：${model.pythonLimits.timeoutSeconds} 秒 / 每路 ${model.pythonLimits.outputChars} 字符 · 修改")
    }
    if (open) {
        var seconds by remember { mutableStateOf(model.pythonLimits.timeoutSeconds.toString()) }
        var output by remember { mutableStateOf(model.pythonLimits.outputChars.toString()) }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Python 运行限制") },
            text = {
                Column {
                    Text("适用于手机本地运行 Python，设置保存在手机上，两个运行入口共用。")
                    OutlinedTextField(value = seconds, onValueChange = { seconds = it; error = null },
                        label = { Text("运行时间（秒，1–30）") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(value = output, onValueChange = { output = it; error = null },
                        label = { Text("每路输出字符数（256–32768）") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val time = seconds.toIntOrNull()
                    val count = output.toIntOrNull()
                    if (time == null || time !in PythonLimits.TIME_RANGE || count == null || count !in PythonLimits.OUTPUT_RANGE) {
                        error = "请输入范围内的整数。"
                    } else {
                        model.savePythonLimits(PythonLimits(time, count))
                        open = false
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("取消") } }
        )
    }
}
