package edu.xiaohang.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.xiaohang.assistant.workflow.CourseExamples

@Composable
fun WorkspaceScreen(model: AssistantViewModel, onBack: () -> Unit, onCode: () -> Unit, onNew: () -> Unit) {
    PageHeader("任务工作区", "查看角色分工，以及每一步如何衔接。", onBack)
    val input = model.submittedInput
    if (input == null || model.results.isEmpty()) {
        DemoNotice("当前没有可展示的示例，请先创建任务。")
        PrimaryAction("返回新建任务", onClick = onNew)
        return
    }
    DemoNotice()
    StudyCard {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tag(input.language)
            Tag("本次输入", background = TealSoft, foreground = Teal)
        }
        Text(input.requirement, style = MaterialTheme.typography.titleMedium, color = Ink, fontWeight = FontWeight.SemiBold)
        Text("下方为预置的${if (input.language == "C") CourseExamples.C_TITLE else CourseExamples.PYTHON_TITLE}教学示例，并未分析上述输入。", color = Muted, style = MaterialTheme.typography.bodySmall, lineHeight = 19.sp)
    }
    SectionHeading("四步协作", "点击阶段查看它在示例中的职责")
    var selectedStage by rememberSaveable { mutableIntStateOf(0) }
    model.results.forEachIndexed { index, stage ->
        StudyCard(color = if (selectedStage == index) BlueSoft else Color.White) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NumberBadge("0${index + 1}", background = if (selectedStage == index) Blue else BlueSoft, foreground = if (selectedStage == index) Color.White else Blue)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stage.title, fontWeight = FontWeight.Bold, color = Ink)
                    Text("${stage.role}  ·  ${stage.subtitle}", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { selectedStage = if (selectedStage == index) -1 else index }) {
                    Text(if (selectedStage == index) "收起" else "查看")
                }
            }
            if (selectedStage == index) Text(stage.content, color = Ink, style = MaterialTheme.typography.bodyMedium, lineHeight = 22.sp)
        }
    }
    PrimaryAction("查看示例代码与讲解  →", onClick = onCode)
    SecondaryAction("返回编辑输入", onClick = onNew)
}

@Composable
fun CodeScreen(model: AssistantViewModel, onBack: () -> Unit, onDebug: () -> Unit) {
    PageHeader("代码与讲解", "结合示例思路、代码和审查说明阅读。", onBack)
    val input = model.submittedInput
    if (input == null) {
        DemoNotice("当前没有可展示的示例，请返回新建任务。")
        return
    }
    DemoNotice("下方是预置课程示例，不是根据你的需求生成的代码，也未在应用中执行。")
    StudyCard {
        Tag("示例思路", background = TealSoft, foreground = Teal)
        Text(if (input.language == "C") "先读取数量，再用数组保存输入；从第一个数开始比较，最后输出最大值。" else "先判断输入是否为空，再把成绩转换为数字，最后求平均值。", color = Ink, lineHeight = 23.sp)
        Text(if (input.language == "C") "重点：数组下标、循环与输入检查。" else "重点：列表、空输入与异常处理。", style = MaterialTheme.typography.bodySmall, color = Muted)
    }
    var selectedCode by rememberSaveable { mutableStateOf("example") }
    var codeVisible by rememberSaveable { mutableStateOf(!input.showThoughtFirst) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = selectedCode == "example", onClick = { selectedCode = "example" }, label = { Text("示例代码") })
        if (input.existingCode.isNotBlank()) {
            FilterChip(selected = selectedCode == "original", onClick = { selectedCode = "original" }, label = { Text("我的代码") })
        }
    }
    val code = if (selectedCode == "original") input.existingCode else if (input.language == "C") CourseExamples.cCode else CourseExamples.pythonCode
    val clipboard = LocalClipboardManager.current
    StudyCard(color = Color(0xFF17283F)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(if (selectedCode == "original") "你提交的原始代码" else "预置示例代码", color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(input.language, color = Color(0xFFB4C6E6), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { codeVisible = !codeVisible }) { Text(if (codeVisible) "收起" else "展开", color = Color(0xFFBFD0FF)) }
        }
        if (codeVisible) {
            Text(
                code,
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                color = Color(0xFFE7EFFD),
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 21.sp,
                softWrap = false,
            )
            TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) { Text("复制代码", color = Color(0xFFBFD0FF)) }
        } else {
            Text("代码已折叠，点击“展开”查看。", color = Color(0xFFB4C6E6), style = MaterialTheme.typography.bodySmall)
        }
    }
    SectionHeading("阅读提示")
    StudyCard {
        Text("01  先理解输入和输出", color = Ink, fontWeight = FontWeight.SemiBold)
        Text("02  对照代码检查循环和条件", color = Ink, fontWeight = FontWeight.SemiBold)
        Text("03  自己准备边界数据进行验证", color = Ink, fontWeight = FontWeight.SemiBold)
    }
    PrimaryAction("打开报错反馈  →", onClick = onDebug)
}

@Composable
fun DebugScreen(model: AssistantViewModel, onBack: () -> Unit) {
    PageHeader("报错反馈", "把编译信息或测试结果带回来，一起定位问题。", onBack)
    DemoNotice("调试服务尚未接入。这里可以体验输入界面，但不会提交或分析内容。")
    StudyCard {
        Tag("如何描述问题", background = TealSoft, foreground = Teal)
        Text("1. 粘贴完整报错或描述实际输出。\n2. 如果可能，补充测试输入和期望结果。", color = Ink, style = MaterialTheme.typography.bodyMedium, lineHeight = 23.sp)
    }
    SectionHeading("你的反馈", "例如编译错误、运行异常，或与预期不同的输出")
    StudyField(value = model.feedback, onValueChange = { model.feedback = it }, label = "报错或测试结果", placeholder = "例如：ZeroDivisionError: division by zero", lines = 5)
    PrimaryAction("提交分析（待接入）", onClick = {}, enabled = false)
    Text("分析功能上线后，将结合当前代码版本给出依据、原因和验证建议。", color = Muted, style = MaterialTheme.typography.bodySmall, lineHeight = 19.sp)
}

@Composable
fun HistoryScreen(model: AssistantViewModel, onResume: () -> Unit, onNew: () -> Unit) {
    PageHeader("历史任务", "回看之前的问题与学习过程。")
    DemoNotice("持久化记录尚未接入；退出应用后不会保留本次内容。")
    val input = model.submittedInput
    if (input != null && model.results.isNotEmpty()) {
        SectionHeading("本次会话")
        StudyCard {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Tag(input.language); Tag("未保存", background = Warm, foreground = Color(0xFF956523)) }
            Text(input.requirement, fontWeight = FontWeight.SemiBold, color = Ink)
            Text("预置示例 · 仅保存在当前会话", color = Muted, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onResume) { Text("继续查看  →") }
        }
    } else {
        StudyCard {
            Text("还没有任务记录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Ink)
            Text("从一个 C 或 Python 编程问题开始。", color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
        PrimaryAction("开始新任务", onClick = onNew)
    }
}

@Composable
fun SettingsScreen() {
    PageHeader("我的学习空间", "了解当前功能与使用方式。")
    StudyCard {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NumberBadge("航")
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("小航 AI 编程助手", color = Ink, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("为 C 和 Python 学习而设计", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    SectionHeading("当前状态")
    StudyCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("模型服务", color = Ink); Tag("未接入", background = Warm, foreground = Color(0xFF956523)) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("历史保存", color = Ink); Tag("待接入", background = Warm, foreground = Color(0xFF956523)) }
        Text("当前页面使用固定演示数据，不会执行代码。", color = Muted, style = MaterialTheme.typography.bodySmall, lineHeight = 19.sp)
    }
    SectionHeading("学习提示")
    StudyCard {
        Text("先读思路，再核对代码", fontWeight = FontWeight.SemiBold, color = Ink)
        Text("练习时尝试独立分析输入、输出与边界条件，再结合示例检查自己的理解。", color = Muted, style = MaterialTheme.typography.bodyMedium, lineHeight = 22.sp)
    }
    Text("界面预览版  0.1", color = Muted, style = MaterialTheme.typography.bodySmall)
}
