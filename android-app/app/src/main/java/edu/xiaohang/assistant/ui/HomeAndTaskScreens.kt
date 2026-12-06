package edu.xiaohang.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.xiaohang.assistant.workflow.CourseExamples

@Composable
fun HomeScreen(onNew: () -> Unit, onTemplate: (String) -> Unit, onHistory: () -> Unit, hasSession: Boolean, onResume: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        NumberBadge("航", background = Blue, foreground = Color.White)
        Column {
            Text("小航 AI 编程助手", color = Ink, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text("你的编程学习工作台", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth().background(
            Brush.linearGradient(listOf(Color(0xFF253C85), Color(0xFF3859B2), Color(0xFF377C91))),
            RoundedCornerShape(24.dp),
        ).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Tag("C  ·  PYTHON", background = Color.White.copy(alpha = 0.16f), foreground = Color.White)
        Text("把编程问题，\n一步步弄明白。", color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, lineHeight = 34.sp)
        Text("从理解题意到审查代码，陪你梳理每一步。", color = Color.White.copy(alpha = 0.84f), style = MaterialTheme.typography.bodyMedium, lineHeight = 22.sp)
        androidx.compose.material3.Button(
            onClick = onNew,
            shape = RoundedCornerShape(12.dp),
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF2A4AAC)),
        ) { Text("开始新任务  →", fontWeight = FontWeight.Bold) }
    }
    InfoNotice("提交任务需要连接模型服务。Python 优先本机隔离运行，不兼容时可回退电脑；C 需要电脑服务和 Docker。")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        SectionHeading("从课程练习开始", "选择一个示例，内容可在提交前编辑")
    }
    var exampleLanguage by rememberSaveable { mutableStateOf("C") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("C", "Python").forEach { language ->
            FilterChip(selected = exampleLanguage == language, onClick = { exampleLanguage = language }, label = { Text(language) })
        }
    }
    CourseExamples.exercises.filter { it.language == exampleLanguage }.forEach { exercise ->
        StudyCard {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NumberBadge(if (exercise.language == "C") "C" else "Py", background = if (exercise.language == "C") BlueSoft else TealSoft)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(exercise.title, fontWeight = FontWeight.Bold, color = Ink)
                    Text(exercise.topic, color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (exercise.example.isNotBlank()) Text(exercise.example, color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { onTemplate(exercise.id) }) { Text("试试看 ›") }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        SectionHeading("最近的学习")
        TextButton(onClick = onHistory) { Text("查看历史 ›") }
    }
    StudyCard {
        Text(if (hasSession) "当前学习任务" else "开始你的第一个任务", fontWeight = FontWeight.SemiBold, color = Ink)
        Text(if (hasSession) "继续查看当前任务的分析与代码。" else "提交任务后可在历史中查看记录。", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (hasSession) TextButton(onClick = onResume) { Text("继续查看 ›") }
    }
}

@Composable
fun TaskScreen(model: AssistantViewModel, onBack: () -> Unit, onRun: () -> Unit, onResume: () -> Unit) {
    var showExtra by rememberSaveable { mutableStateOf(model.examples.isNotBlank()) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    PageHeader("新建编程任务", "把问题说清楚，后续就能更有针对性地分析。", onBack)
    InfoNotice("任务内容将发送至所配置的模型服务，请勿填写密钥等敏感信息。")
    SectionHeading("选择编程语言", "首版面向本科 C 语言与 Python 课程")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf("C", "Python").forEach { language ->
            FilterChip(selected = model.language == language, onClick = { model.language = language }, label = { Text(language) }, enabled = !model.busy)
        }
    }
    SectionHeading("描述你的问题", "可以粘贴题目，或说明你希望理解的代码")
    StudyField(
        value = model.requirement, onValueChange = { model.requirement = it },
        label = "编程需求 *", placeholder = "例如：用数组存放一组整数，求出最大值", lines = 4, enabled = !model.busy,
    )
    SectionHeading("补充信息", "已有代码和约束可以帮助后续分析")
    CodeEditor(model.existingCode, { model.existingCode = it }, model.language, "已有代码（选填）", !model.busy && !model.actionBusy, lines = 4)
    StudyField(
        value = model.constraints, onValueChange = { model.constraints = it },
        label = "课程要求或限制（选填）", placeholder = "例如：不使用全局变量", lines = 2, enabled = !model.busy,
    )
    TextButton(onClick = { showExtra = !showExtra }) { Text(if (showExtra) "收起输入输出示例  ˄" else "添加输入输出示例  ˅") }
    if (showExtra) StudyField(
        value = model.examples, onValueChange = { model.examples = it },
        label = "输入输出示例（选填）", placeholder = "例如：输入 3 1 5 2，输出 5", lines = 3, enabled = !model.busy,
    )
    SectionHeading("阅读偏好", "仅控制代码的初始展示方式")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = model.showThoughtFirst, onClick = { model.showThoughtFirst = true }, label = { Text("先看思路") }, enabled = !model.busy)
        FilterChip(selected = !model.showThoughtFirst, onClick = { model.showThoughtFirst = false }, label = { Text("直接看代码") }, enabled = !model.busy)
    }
    model.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    PrimaryAction(if (model.busy) "任务进行中…" else "开始分析  →", onClick = onRun, enabled = !model.busy && !model.actionBusy)
    if (model.results.isNotEmpty()) SecondaryAction("继续查看当前任务", onClick = onResume)
    Text("生成内容需自行检查；应用不会自动执行代码。", style = MaterialTheme.typography.bodySmall, color = Muted)
    Text("当前表单自动保存在本机；关闭应用后可继续编辑。", style = MaterialTheme.typography.bodySmall, color = Muted)
    TextButton(onClick = { confirmClear = true }, enabled = !model.busy && !model.actionBusy && model.hasDraft()) { Text("清空任务草稿") }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("清空任务草稿？") },
        text = { Text("将清空当前表单，不会删除已保存的历史任务。") },
        confirmButton = { TextButton(onClick = { model.clearTaskDraft(); confirmClear = false }) { Text("清空") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
}

@Composable
fun StudyField(value: String, onValueChange: (String) -> Unit, label: String, placeholder: String, lines: Int, enabled: Boolean = true) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        minLines = lines,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Color.White,
            unfocusedContainerColor = Color.White,
            unfocusedBorderColor = Line,
            focusedBorderColor = Blue,
        ),
    )
}
