package edu.xiaohang.assistant.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

@Composable
fun CodeEditor(value: String, onValueChange: (String) -> Unit, language: String, label: String, enabled: Boolean, lines: Int = 8) {
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    var notice by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(value) {
        if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    }
    fun update(next: TextFieldValue) {
        val changed = field.text != next.text
        field = next
        if (changed) { notice = ""; onValueChange(next.text) }
    }
    fun indent(add: Boolean) {
        val cursor = field.selection.min
        val start = field.text.lastIndexOf('\n', (cursor - 1).coerceAtLeast(-1)) + 1
        if (add) {
            val text = field.text.replaceRange(start, start, "    ")
            update(TextFieldValue(text, TextRange(field.selection.start + 4, field.selection.end + 4)))
        } else {
            val count = field.text.substring(start).takeWhile { it == ' ' }.take(4).length
            if (count > 0) {
                val text = field.text.removeRange(start, start + count)
                fun adjusted(pos: Int) = if (pos <= start) pos else (pos - count).coerceAtLeast(start)
                update(TextFieldValue(text, TextRange(adjusted(field.selection.start), adjusted(field.selection.end))))
            }
        }
    }
    Column {
        OutlinedTextField(
            value = field,
            onValueChange = { next ->
                val pos = field.selection.start
                val isNewline = field.selection.collapsed && next.text == field.text.replaceRange(pos, pos, "\n")
                if (isNewline) {
                    val line = field.text.substring(field.text.lastIndexOf('\n', (pos - 1).coerceAtLeast(-1)) + 1, pos)
                    val prefix = line.takeWhile { it == ' ' || it == '\t' }
                    val extra = if ((language == "Python" && line.trimEnd().endsWith(":")) ||
                        (language == "C" && line.trimEnd().endsWith("{"))) "    " else ""
                    val indent = prefix + extra
                    update(next.copy(text = next.text.replaceRange(pos + 1, pos + 1, indent), selection = TextRange(pos + 1 + indent.length)))
                } else update(next)
            },
            modifier = Modifier.fillMaxWidth(), label = { Text(label) },
            placeholder = { Text("在此输入或粘贴代码") },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            minLines = lines, maxLines = 16, enabled = enabled,
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(enabled = enabled, onClick = { indent(true) }) { Text("增加缩进") }
            TextButton(enabled = enabled, onClick = { indent(false) }) { Text("减少缩进") }
            TextButton(enabled = enabled, onClick = {
                val text = clipboard.getText()?.text
                if (text.isNullOrEmpty()) notice = "剪贴板没有可粘贴的文本。"
                else {
                    val start = field.selection.min; val end = field.selection.max
                    update(TextFieldValue(field.text.replaceRange(start, end, text), TextRange(start + text.length)))
                    notice = "已在光标处粘入代码。"
                }
            }) { Text("粘入剪贴板") }
        }
        if (notice.isNotEmpty()) Text(notice, color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}
