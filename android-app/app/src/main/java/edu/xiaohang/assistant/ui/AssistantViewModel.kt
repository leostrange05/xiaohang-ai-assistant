package edu.xiaohang.assistant.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import edu.xiaohang.assistant.BuildConfig
import edu.xiaohang.assistant.data.TaskRecord
import edu.xiaohang.assistant.data.TaskStore
import edu.xiaohang.assistant.data.DebugTurn
import edu.xiaohang.assistant.network.ExecutionResult
import edu.xiaohang.assistant.python.LocalPythonRunner
import edu.xiaohang.assistant.python.PythonLimits
import edu.xiaohang.assistant.connections.AccessClientFactory
import edu.xiaohang.assistant.connections.AccessAttribution
import edu.xiaohang.assistant.connections.AccessFailure
import edu.xiaohang.assistant.network.ModelRequest
import edu.xiaohang.assistant.workflow.CourseExamples
import edu.xiaohang.assistant.workflow.RealWorkflow
import edu.xiaohang.assistant.workflow.StageResult
import edu.xiaohang.assistant.workflow.TaskInput
import edu.xiaohang.assistant.workflow.contextFor
import edu.xiaohang.assistant.workflow.displayStage
import edu.xiaohang.assistant.workflow.emptyStages
import edu.xiaohang.assistant.workflow.validateStage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private sealed interface StoreOperation {
    data class Save(val record: TaskRecord) : StoreOperation
    data class Delete(val id: String) : StoreOperation
    data class Rename(val id: String, val title: String) : StoreOperation
}

class AssistantViewModel(application: Application) : AndroidViewModel(application) {
    private val store = TaskStore(application)
    private val settings = application.getSharedPreferences("service", 0)
    private val pythonSettings = application.getSharedPreferences("python_execution", 0)
    private val saves = Channel<StoreOperation>(Channel.UNLIMITED)
    private val defaultUrl = if (BuildConfig.DEBUG) "http://10.0.2.2:8765" else ""

    var serviceUrl by mutableStateOf(settings.getString("base_url", defaultUrl) ?: defaultUrl)
    // The optional access token stays in memory and is never persisted.
    var serviceToken by mutableStateOf("")
    var requirement by mutableStateOf("")
    var language by mutableStateOf("C")
    var constraints by mutableStateOf("")
    var existingCode by mutableStateOf("")
    var examples by mutableStateOf("")
    var showThoughtFirst by mutableStateOf(true)
    var feedback by mutableStateOf("")
    var debugCode by mutableStateOf("")
        private set
    var debugCodeLabel by mutableStateOf("")
        private set
    var executionStdin by mutableStateOf("")
    var executionResult by mutableStateOf<ExecutionResult?>(null)
        private set
    var executedCode by mutableStateOf("")
        private set
    var executedStdin by mutableStateOf("")
        private set
    var runnerLanguage by mutableStateOf("C")
    var runnerCode by mutableStateOf("")
    var runnerStdin by mutableStateOf("")
    var pythonRunsOnComputer by mutableStateOf(pythonSettings.getBoolean("run_on_computer", false))
        private set
    var pythonLimits by mutableStateOf(PythonLimits(
        pythonSettings.getInt("timeout_seconds", 8).coerceIn(PythonLimits.TIME_RANGE),
        pythonSettings.getInt("output_chars", 8192).coerceIn(PythonLimits.OUTPUT_RANGE)
    ))
        private set
    var runnerResult by mutableStateOf<ExecutionResult?>(null)
        private set
    var runnerError by mutableStateOf<String?>(null)
        private set
    var debugResult by mutableStateOf("")
        private set
    private var debugHistory = "[]"
    var debugConversation by mutableStateOf<List<DebugTurn>>(emptyList())
        private set
    var records by mutableStateOf<List<TaskRecord>>(emptyList())
        private set
    var historyLoading by mutableStateOf(false)
        private set
    var historyError by mutableStateOf<String?>(null)
        private set
    var historyWarning by mutableStateOf<String?>(null)
        private set
    var storageError by mutableStateOf<String?>(null)
        private set
    var results by mutableStateOf<List<StageResult>>(emptyList())
        private set
    var submittedInput by mutableStateOf<TaskInput?>(null)
        private set
    var rememberContext by mutableStateOf(true)
        private set
    var busy by mutableStateOf(false)
        private set
    var actionBusy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var actionError by mutableStateOf<String?>(null)
        private set
    private var taskId: String? = null
    private var taskTitle: String = ""

    init {
        viewModelScope.launch {
            for (operation in saves) {
                try {
                    withContext(Dispatchers.IO) {
                        when (operation) {
                            is StoreOperation.Save -> store.save(operation.record)
                            is StoreOperation.Delete -> store.delete(operation.id)
                            is StoreOperation.Rename -> store.rename(operation.id, operation.title)
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    storageError = "本地记录操作失败，请检查设备存储空间后重试。"
                    continue
                }
                try {
                    val read = withContext(Dispatchers.IO) { store.list() }
                    records = read.records
                    historyWarning = if (read.unreadableCount > 0) "有 ${read.unreadableCount} 条历史记录无法读取，原数据未删除。" else null
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { storageError = "本地操作已完成，但历史列表刷新失败；请在历史页重试。" }
            }
        }
        refreshHistory()
    }

    private fun client() = AccessClientFactory.create(getApplication(), serviceUrl, serviceToken)
    private suspend fun runCode(language: String, code: String, stdin: String): ExecutionResult {
        if (!language.equals("Python", ignoreCase = true)) return client().execute(language, code, stdin)
        if (!pythonRunsOnComputer) return LocalPythonRunner(getApplication()).execute(code, stdin, pythonLimits)
        val result = client().execute("Python", code, stdin)
        return result.copy(limits = listOf("电脑 Docker", result.limits).filter { it.isNotBlank() }.joinToString(" · "))
    }

    fun savePythonExecutionTarget(onComputer: Boolean) {
        if (actionBusy || pythonRunsOnComputer == onComputer) return
        pythonRunsOnComputer = onComputer
        pythonSettings.edit().putBoolean("run_on_computer", onComputer).apply()
        if (runnerLanguage.equals("Python", ignoreCase = true)) clearRunnerResult()
        if (submittedInput?.language.equals("Python", ignoreCase = true)) clearExecutionResult()
    }

    fun savePythonLimits(limits: PythonLimits) {
        pythonLimits = limits
        pythonSettings.edit().putInt("timeout_seconds", limits.timeoutSeconds).putInt("output_chars", limits.outputChars).apply()
    }
    fun saveSettings(url: String, token: String) {
        serviceUrl = url.trim().trimEnd('/')
        serviceToken = token.trim()
        settings.edit().putString("base_url", serviceUrl).apply()
    }
    fun hasDraft() = requirement.isNotBlank() || constraints.isNotBlank() || existingCode.isNotBlank() || examples.isNotBlank()
    fun loadExample(id: String) {
        val exercise = CourseExamples.find(id) ?: return
        language = exercise.language
        requirement = exercise.requirement
        constraints = exercise.constraints
        existingCode = exercise.code
        examples = exercise.example; error = null
    }

    private fun snapshot() {
        val input = submittedInput ?: return
        val id = taskId ?: return
        saves.trySend(StoreOperation.Save(TaskRecord(id, input, results, feedback, debugResult, debugHistory, rememberContext, System.currentTimeMillis(), debugConversation, debugCode, debugCodeLabel, taskTitle)))
    }
    fun refreshHistory() {
        if (historyLoading) return
        historyLoading = true; historyError = null
        viewModelScope.launch {
            try {
                val read = withContext(Dispatchers.IO) { store.list() }
                records = read.records
                historyWarning = if (read.unreadableCount > 0) "有 ${read.unreadableCount} 条历史记录无法读取，原数据未删除。" else null
            }
            catch (_: Exception) { historyError = "无法读取历史记录，请重试" }
            finally { historyLoading = false }
        }
    }
    fun dismissStorageError() { storageError = null }
    fun openRecord(record: TaskRecord) {
        if (busy || actionBusy) return
        taskId = record.id; taskTitle = record.title; submittedInput = record.input; results = record.stages
        requirement = record.input.requirement; language = record.input.language; constraints = record.input.constraints
        existingCode = record.input.existingCode; examples = record.input.examples; showThoughtFirst = record.input.showThoughtFirst
        feedback = record.feedback; debugResult = record.debugResult; debugHistory = record.debugHistory; rememberContext = record.rememberContext
        debugConversation = record.debugConversation
        debugCode = record.debugCode; debugCodeLabel = record.debugCodeLabel
        executionResult = null; error = null; actionError = null
    }
    fun deleteRecord(record: TaskRecord) {
        if (busy || actionBusy) return
        saves.trySend(StoreOperation.Delete(record.id))
        if (taskId == record.id) { taskId = null; submittedInput = null; results = emptyList(); debugResult = ""; debugConversation = emptyList() }
    }
    fun renameRecord(record: TaskRecord, title: String) {
        if (busy || actionBusy) return
        val trimmed = title.trim().take(80)
        if (taskId == record.id) taskTitle = trimmed
        saves.trySend(StoreOperation.Rename(record.id, trimmed))
    }
    fun clearMemory() {
        if (busy || actionBusy) return
        val input = submittedInput ?: return
        submittedInput = input.copy(constraints = "")
        constraints = ""; rememberContext = false; debugHistory = "[]"
        snapshot()
    }

    fun submitTask(onStart: () -> Unit) {
        if (busy || actionBusy) return
        if (requirement.isBlank()) { error = "请先描述你的编程问题"; return }
        if (listOf(requirement, constraints, existingCode, examples).any { it.length > 8000 }) { error = "单项内容请控制在 8000 字以内"; return }
        error = null; actionError = null
        submittedInput = TaskInput(requirement.trim(), language, constraints.trim(), existingCode, examples, showThoughtFirst)
        taskId = UUID.randomUUID().toString(); taskTitle = ""; results = emptyStages(); rememberContext = true
        feedback = ""; debugResult = ""; debugHistory = "[]"; debugConversation = emptyList(); debugCode = ""; debugCodeLabel = ""; executionResult = null
        startStages(0); onStart()
    }
    fun retryFailed() {
        if (busy || actionBusy || !rememberContext) return
        val index = results.indexOfFirst { it.status == "failed" }
        if (index >= 0) startStages(index)
    }
    private fun startStages(index: Int) {
        val input = submittedInput ?: return
        busy = true
        snapshot()
        viewModelScope.launch {
            try {
                results = RealWorkflow(client()).run(input, results, index) { stages -> results = stages; snapshot() }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "任务未能完成" }
            finally { busy = false; snapshot() }
        }
    }
    fun currentCode(): String {
        val stage = results.lastOrNull { it.status == "succeeded" && it.roleCode in setOf("reviser", "generator") }
        return try { if (stage == null) "" else JSONObject(stage.raw).optString("code") } catch (_: Exception) { "" }
    }
    fun requestDebug() {
        val input = submittedInput ?: return
        if (busy || actionBusy) return
        if (feedback.isBlank()) { actionError = "请先填写报错或测试结果"; return }
        if (feedback.length > 8000) { actionError = "反馈内容请控制在 8000 字以内"; return }
        val code = debugCode.ifBlank { currentCode().ifBlank { input.existingCode } }
        if (code.isBlank()) { actionError = "没有可供分析的代码"; return }
        val question = feedback.trim()
        actionBusy = true; actionError = null; debugResult = ""
        debugConversation = debugConversation + DebugTurn(question, "", "running", System.currentTimeMillis(), debugCodeLabel.ifBlank { "任务最新代码" }, code)
        val turnIndex = debugConversation.lastIndex
        snapshot()
        val context = contextFor(input, if (rememberContext) results else emptyList(), code, question)
            .put("debug_history", if (rememberContext) JSONArray(debugHistory) else JSONArray()).toString()
        viewModelScope.launch {
            try {
                val response = client().request(ModelRequest("debugger", input.language, "根据代码和报错提供定位依据与修复建议", context))
                debugResult = displayStage("debugger", validateStage("debugger", response.content)) + AccessAttribution.describe(response.content)
                debugConversation = debugConversation.toMutableList().also { it[turnIndex] = it[turnIndex].copy(answer = debugResult, status = "succeeded") }
                if (rememberContext) {
                    val previous = JSONArray(debugHistory)
                    val turns = JSONArray()
                    for (i in maxOf(0, previous.length() - 9) until previous.length()) turns.put(previous.get(i))
                    turns.put(JSONObject().put("feedback", question).put("answer", debugResult).put("code_label", debugCodeLabel.ifBlank { "任务最新代码" }))
                    debugHistory = turns.toString()
                }
                feedback = ""
                snapshot()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val message = e.message ?: "调试请求失败"
                debugConversation = debugConversation.toMutableList().also { it[turnIndex] = it[turnIndex].copy(answer = message, status = "failed") }
                snapshot()
            } finally { actionBusy = false }
        }
    }
    fun executeCode(code: String) {
        val input = submittedInput ?: return
        if (busy || actionBusy) return
        if (code.isBlank()) { actionError = "没有可运行的代码"; return }
        actionBusy = true; actionError = null; executionResult = null
        val stdin = executionStdin
        viewModelScope.launch {
            try { executionResult = runCode(input.language, code, stdin); executedCode = code; executedStdin = stdin }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { actionError = executionError(e) }
            finally { actionBusy = false }
        }
    }
    fun clearExecutionResult() { executionResult = null; executedCode = ""; executedStdin = ""; actionError = null }
    private fun executionError(error: Exception): String = if (error is AccessFailure && error.code in setOf("timeout", "unreachable")) {
        "无法连接运行服务或等待超时。请检查电脑服务是否启动、隔离执行是否开启，以及地址和设备连接。"
    } else error.message ?: "隔离执行失败"
    fun clearActionError() { actionError = null }
    fun prepareTaskDebug(code: String, label: String, result: ExecutionResult? = null, stdin: String = "", expected: String? = null) {
        if (busy || actionBusy || submittedInput == null || code.isBlank()) return
        debugCode = code; debugCodeLabel = label
        if (result != null) {
            val report = executionFeedback(result, stdin, expected)
            feedback = listOf(feedback.takeIf { it.isNotBlank() }, report).filterNotNull().joinToString("\n\n").take(8000)
        }
        actionError = null; snapshot()
    }
    fun prepareRunnerDebug(expected: String? = null) {
        val result = runnerResult ?: return
        if (busy || actionBusy || runnerCode.isBlank()) return
        snapshot()
        val input = TaskInput("分析独立运行的代码及测试结果", runnerLanguage, "", runnerCode)
        taskId = UUID.randomUUID().toString(); taskTitle = "运行调试"; submittedInput = input; results = emptyStages(); rememberContext = true
        requirement = input.requirement; language = input.language; constraints = ""; existingCode = runnerCode; examples = ""
        debugHistory = "[]"; debugConversation = emptyList(); debugResult = ""; feedback = ""
        prepareTaskDebug(runnerCode, "独立运行代码", result, runnerStdin, expected)
    }
    private fun executionFeedback(result: ExecutionResult, stdin: String, expected: String?): String {
        val status = when (result.status) { "timeout" -> "超时"; "output_limit" -> "输出超出限制"; else -> "结束，退出码 ${result.exitCode}" }
        return "请结合以下真实运行结果分析：\n状态：$status\n标准输入：\n${stdin.take(1000).ifEmpty { "（空）" }}\n标准输出：\n${result.stdout.take(2500).ifEmpty { "（空）" }}\n错误输出：\n${result.stderr.take(2500).ifEmpty { "（空）" }}" +
            (expected?.let { "\n预期输出：\n${it.take(1500).ifEmpty { "（空）" }}" } ?: "")
    }
    fun clearRunnerResult() { runnerResult = null; runnerError = null }
    fun importRunnerCode(language: String, code: String) {
        if (actionBusy) return
        runnerLanguage = language; runnerCode = code; runnerStdin = ""
        clearRunnerResult()
    }
    fun runStandaloneCode() {
        if (busy || actionBusy) return
        if (runnerCode.isBlank()) { runnerError = "请先输入代码"; return }
        actionBusy = true; clearRunnerResult()
        val language = runnerLanguage; val code = runnerCode; val stdin = runnerStdin
        viewModelScope.launch {
            try { runnerResult = runCode(language, code, stdin) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { runnerError = executionError(e) }
            finally { actionBusy = false }
        }
    }
}
