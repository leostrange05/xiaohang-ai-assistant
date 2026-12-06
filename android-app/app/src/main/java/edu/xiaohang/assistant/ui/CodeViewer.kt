package edu.xiaohang.assistant.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

@Composable
fun CodeViewer(code: String, language: String, dark: Boolean = false) {
    val highlighted = remember(code, language, dark) {
        val keywords = if (language == "C") "int|char|float|double|void|return|if|else|for|while|do|break|continue|const|sizeof|struct|typedef|unsigned|long|static" else "def|return|if|elif|else|for|while|in|break|continue|import|from|as|try|except|finally|raise|with|class|lambda|and|or|not|True|False|None|pass"
        val comments = if (language == "C") "//[^\\n]*|#[^\\n]*" else "#[^\\n]*"
        val pattern = Regex("(?m)($comments|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|\\b(?:$keywords)\\b|\\b\\d+(?:\\.\\d+)?\\b)")
        buildAnnotatedString {
            append(code)
            pattern.findAll(code).forEach { match ->
                val token = match.value
                val color = when {
                    token.startsWith("//") || token.startsWith("#") -> if (dark) Color(0xFF9AAFC5) else Color(0xFF687C88)
                    token.startsWith("\"") || token.startsWith("'") -> if (dark) Color(0xFFA9DCA6) else Color(0xFF287147)
                    token.firstOrNull()?.isDigit() == true -> if (dark) Color(0xFFF4CA89) else Color(0xFF9B5D18)
                    else -> if (dark) Color(0xFF9FC4FF) else Color(0xFF315EAF)
                }
                addStyle(SpanStyle(color = color), match.range.first, match.range.last + 1)
            }
        }
    }
    val lineNumbers = remember(code) { code.split('\n').indices.joinToString("\n") { (it + 1).toString() } }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Text(lineNumbers, color = if (dark) Color(0xFF8FA5C0) else Muted, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 21.sp, softWrap = false)
        Text("  ")
        Text(highlighted, color = if (dark) Color(0xFFE7EFFD) else Ink, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 21.sp, softWrap = false)
    }
}
