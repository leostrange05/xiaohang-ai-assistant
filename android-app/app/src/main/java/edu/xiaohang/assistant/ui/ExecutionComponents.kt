package edu.xiaohang.assistant.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import edu.xiaohang.assistant.network.ExecutionResult

@Composable
fun ExpectedOutputInput(enabled: Boolean, checked: Boolean, onCheckedChange: (Boolean) -> Unit, expected: String, onExpectedChange: (String) -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
        Text("对照一条测试用例", style = MaterialTheme.typography.bodyMedium)
    }
    if (checked) StudyField(expected, onExpectedChange, "预期标准输出", "输入这组测试数据的预期结果；可以为空", 2, enabled)
}

@Composable
fun ExecutionResultCard(result: ExecutionResult, compare: Boolean, expected: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(result) { mutableStateOf("") }
    StudyCard {
        Text(when (result.status) {
            "timeout" -> "执行超时"
            "output_limit" -> "输出超出限制"
            "cancelled" -> "已停止运行"
            "finished" -> if (result.exitCode == 0) "运行结束 · 退出码 0" else "程序异常结束 · 退出码 ${result.exitCode}"
            else -> "执行状态：${result.status}"
        }, fontWeight = FontWeight.Bold)
        if (result.status in setOf("timeout", "cancelled")) Text("以下为终止前已收到的输出，可能不完整。", color = Muted, style = MaterialTheme.typography.bodySmall)
        Text("标准输出：\n${result.stdout.ifEmpty { "（空）" }}", fontFamily = FontFamily.Monospace)
        if (result.stdout.isNotEmpty()) TextButton(onClick = { clipboard.setText(AnnotatedString(result.stdout)); copied = "已复制标准输出。" }) { Text("复制标准输出") }
        if (result.stderr.isNotBlank()) Text("错误输出：\n${result.stderr}", fontFamily = FontFamily.Monospace)
        if (result.stderr.isNotEmpty()) TextButton(onClick = { clipboard.setText(AnnotatedString(result.stderr)); copied = "已复制错误输出。" }) { Text("复制错误输出") }
        if (copied.isNotEmpty()) Text(copied, color = Muted, style = MaterialTheme.typography.bodySmall)
        if (compare) {
            Text("预期输出：\n${expected.ifEmpty { "（空）" }}", fontFamily = FontFamily.Monospace)
            val comparable = result.status == "finished" && result.exitCode == 0
            fun normalize(s: String) = s.replace("\r\n", "\n").trimEnd('\n')
            val comparison = when {
                !comparable -> "程序未正常结束，无法判定用例匹配。"
                normalize(result.stdout) == normalize(expected) -> "当前用例匹配；不代表其他用例也正确。"
                else -> "当前用例不匹配，请检查输入、输出及边界条件。"
            }
            Text(comparison, fontWeight = FontWeight.SemiBold)
            Text("对照忽略行尾换行，保留其他空格；提示语也属于标准输出。", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Text(result.limits, style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}
