package edu.xiaohang.assistant.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import edu.xiaohang.assistant.data.TaskRecord

private enum class Page { HOME, TASK, WORKSPACE, CODE, DEBUG, RUN, HISTORY, SETTINGS }

@Composable
fun AssistantApp(
    model: AssistantViewModel = viewModel(),
    connectionSettings: (@Composable () -> Unit)? = null,
    onConnectionSettings: (() -> Unit)? = null,
) {
    var pageName by rememberSaveable { mutableStateOf(Page.HOME.name) }
    var debugReturnPage by rememberSaveable { mutableStateOf(Page.CODE.name) }
    var templateToConfirm by rememberSaveable { mutableStateOf<String?>(null) }
    var recordToConfirm by remember { mutableStateOf<TaskRecord?>(null) }
    val page = Page.valueOf(pageName)
    fun go(target: Page) { pageName = target.name }
    fun back() {
        go(when (page) {
            Page.WORKSPACE -> Page.TASK
            Page.CODE -> Page.WORKSPACE
            Page.DEBUG -> Page.valueOf(debugReturnPage)
            else -> Page.HOME
        })
    }
    fun selectTemplate(language: String) {
        if (model.hasDraft()) templateToConfirm = language
        else { model.loadExample(language); go(Page.TASK) }
    }

    BackHandler(enabled = page != Page.HOME) { back() }
    templateToConfirm?.let { selected ->
        AlertDialog(
            onDismissRequest = { templateToConfirm = null },
            title = { Text("替换当前输入？") },
            text = { Text("加载课程示例会替换当前表单内容；已保存的任务不会改变。") },
            confirmButton = { TextButton(onClick = {
                model.loadExample(selected)
                templateToConfirm = null
                go(Page.TASK)
            }) { Text("加载示例") } },
            dismissButton = { TextButton(onClick = { templateToConfirm = null }) { Text("保留输入") } },
        )
    }
    recordToConfirm?.let { record ->
        AlertDialog(onDismissRequest = { recordToConfirm = null }, title = { Text("替换当前任务草稿？") },
            text = { Text("打开历史任务会替换当前表单草稿；已保存的历史任务不会改变。") },
            confirmButton = { TextButton(onClick = { model.openRecord(record); recordToConfirm = null; go(Page.WORKSPACE) }) { Text("打开") } },
            dismissButton = { TextButton(onClick = { recordToConfirm = null }) { Text("取消") } })
    }

    Scaffold(
        containerColor = PageBackground,
        bottomBar = {
            if (page == Page.HOME || page == Page.RUN || page == Page.HISTORY || page == Page.SETTINGS) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                    listOf(Triple(Page.HOME, "⌂", "首页"), Triple(Page.RUN, "▷", "运行"), Triple(Page.HISTORY, "≡", "历史"), Triple(Page.SETTINGS, "○", "我的"))
                        .forEach { (target, icon, label) ->
                            NavigationBarItem(
                                selected = page == target,
                                onClick = { go(target) },
                                icon = { Text(icon, style = MaterialTheme.typography.titleLarge) },
                                label = { Text(label) },
                                colors = NavigationBarItemDefaults.colors(indicatorColor = BlueSoft, selectedIconColor = Blue, selectedTextColor = Blue),
                            )
                        }
                }
            }
        },
    ) { padding ->
        key(page) {
            val scroll = rememberScrollState()
            if (page == Page.DEBUG) {
                LaunchedEffect(model.debugConversation.size, model.debugConversation.lastOrNull()?.status) {
                    withFrameNanos { }
                    scroll.animateScrollTo(scroll.maxValue)
                }
            }
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                when (page) {
                    Page.HOME -> HomeScreen(
                        onNew = { go(Page.TASK) },
                        onTemplate = ::selectTemplate,
                        onHistory = { go(Page.HISTORY) },
                        hasSession = model.results.isNotEmpty(),
                        onResume = { go(Page.WORKSPACE) },
                    )
                    Page.TASK -> TaskScreen(model, onBack = ::back, onRun = { model.submitTask { go(Page.WORKSPACE) } }, onResume = { go(Page.WORKSPACE) })
                    Page.WORKSPACE -> WorkspaceScreen(model, onBack = ::back, onCode = { model.clearActionError(); go(Page.CODE) }, onNew = { go(Page.TASK) })
                    Page.CODE -> CodeScreen(model, onBack = ::back, onDebug = { code, label, result, stdin, expected ->
                        model.prepareTaskDebug(code, label, result, stdin, expected); debugReturnPage = Page.CODE.name; go(Page.DEBUG)
                    })
                    Page.DEBUG -> DebugScreen(model, onBack = ::back)
                    Page.RUN -> RunnerScreen(model, onSettings = onConnectionSettings ?: { go(Page.SETTINGS) }, onDebug = { expected ->
                        model.prepareRunnerDebug(expected); debugReturnPage = Page.RUN.name; go(Page.DEBUG)
                    })
                    Page.HISTORY -> HistoryScreen(model, onOpen = { record ->
                        if (model.hasDraft() && (model.requirement != record.input.requirement || model.language != record.input.language ||
                                model.constraints != record.input.constraints || model.existingCode != record.input.existingCode || model.examples != record.input.examples)) {
                            recordToConfirm = record
                        } else { model.openRecord(record); go(Page.WORKSPACE) }
                    }, onNew = { go(Page.TASK) })
                    Page.SETTINGS -> if (connectionSettings != null) connectionSettings() else SettingsScreen(model)
                }
            }
        }
    }
}
