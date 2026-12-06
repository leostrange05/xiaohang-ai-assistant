package edu.xiaohang.assistant.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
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
import edu.xiaohang.assistant.python.PythonLimits

@Composable
fun PythonLimitsSetting(model: AssistantViewModel, enabled: Boolean) {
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
                    Text("仅用于本机 Python；C 的限制由电脑服务设置。设置保存在本机，两个运行入口共用。")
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
