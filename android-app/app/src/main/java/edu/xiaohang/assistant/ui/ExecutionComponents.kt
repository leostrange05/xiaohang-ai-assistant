package edu.xiaohang.assistant.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
    StudyCard {
        Text(when (result.status) { "timeout" -> "执行超时"; "output_limit" -> "输出超出限制"; else -> "执行结束 · 退出码 ${result.exitCode}" }, fontWeight = FontWeight.Bold)
        Text("标准输出：\n${result.stdout.ifEmpty { "（空）" }}", fontFamily = FontFamily.Monospace)
        if (result.stderr.isNotBlank()) Text("错误输出：\n${result.stderr}", fontFamily = FontFamily.Monospace)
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
