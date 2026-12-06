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
import edu.xiaohang.assistant.connections.AccessClientFactory
import edu.xiaohang.assistant.connections.AccessAttribution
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
}

class AssistantViewModel(application: Application) : AndroidViewModel(application) {
    private val store = TaskStore(application)
    private val settings = application.getSharedPreferences("service", 0)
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
    var executionStdin by mutableStateOf("")
    var executionResult by mutableStateOf<ExecutionResult?>(null)
        private set
    var runnerLanguage by mutableStateOf("C")
    var runnerCode by mutableStateOf("")
    var runnerStdin by mutableStateOf("")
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

    init {
        viewModelScope.launch {
            for (operation in saves) {
                try {
                    withContext(Dispatchers.IO) {
                        when (operation) {
                            is StoreOperation.Save -> store.save(operation.record)
                            is StoreOperation.Delete -> store.delete(operation.id)
                        }
                    }
                    records = withContext(Dispatchers.IO) { store.list() }
                } catch (_: Exception) { actionError = "任务保存失败，请检查设备存储空间" }
            }
        }
        refreshHistory()
    }

    private fun client() = AccessClientFactory.create(getApplication(), serviceUrl, serviceToken)
    fun saveSettings(url: String, token: String) {
        serviceUrl = url.trim().trimEnd('/')
        serviceToken = token.trim()
        settings.edit().putString("base_url", serviceUrl).apply()
    }
    fun hasDraft() = requirement.isNotBlank() || constraints.isNotBlank() || existingCode.isNotBlank() || examples.isNotBlank()
    fun loadExample(chosenLanguage: String) {
        language = chosenLanguage
        requirement = if (chosenLanguage == "C") CourseExamples.C_REQUIREMENT else CourseExamples.PYTHON_REQUIREMENT
        constraints = if (chosenLanguage == "C") CourseExamples.C_CONSTRAINTS else CourseExamples.PYTHON_CONSTRAINTS
        existingCode = if (chosenLanguage == "C") CourseExamples.cCode else CourseExamples.pythonCode
        examples = ""; error = null
    }

    private fun snapshot() {
        val input = submittedInput ?: return
        val id = taskId ?: return
        saves.trySend(StoreOperation.Save(TaskRecord(id, input, results, feedback, debugResult, debugHistory, rememberContext, System.currentTimeMillis(), debugConversation)))
    }
    fun refreshHistory() {
        viewModelScope.launch { try { records = withContext(Dispatchers.IO) { store.list() } } catch (_: Exception) { actionError = "无法读取历史记录" } }
    }
    fun openRecord(record: TaskRecord) {
        if (busy || actionBusy) return
        taskId = record.id; submittedInput = record.input; results = record.stages
        requirement = record.input.requirement; language = record.input.language; constraints = record.input.constraints
        existingCode = record.input.existingCode; examples = record.input.examples; showThoughtFirst = record.input.showThoughtFirst
        feedback = record.feedback; debugResult = record.debugResult; debugHistory = record.debugHistory; rememberContext = record.rememberContext
        debugConversation = record.debugConversation
        executionResult = null; error = null; actionError = null
    }
    fun deleteRecord(record: TaskRecord) {
        if (busy || actionBusy) return
        saves.trySend(StoreOperation.Delete(record.id))
        if (taskId == record.id) { taskId = null; submittedInput = null; results = emptyList(); debugResult = ""; debugConversation = emptyList() }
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
        taskId = UUID.randomUUID().toString(); results = emptyStages(); rememberContext = true
        feedback = ""; debugResult = ""; debugHistory = "[]"; debugConversation = emptyList(); executionResult = null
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
        val code = currentCode().ifBlank { input.existingCode }
        if (code.isBlank()) { actionError = "没有可供分析的代码"; return }
        val question = feedback.trim()
        actionBusy = true; actionError = null; debugResult = ""
        debugConversation = debugConversation + DebugTurn(question, "", "running", System.currentTimeMillis())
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
                    turns.put(JSONObject().put("feedback", question).put("answer", debugResult))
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
        viewModelScope.launch {
            try { executionResult = client().execute(input.language, code, executionStdin) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { actionError = e.message ?: "隔离执行失败" }
            finally { actionBusy = false }
        }
    }
    fun clearExecutionResult() { executionResult = null; actionError = null }
    fun clearActionError() { actionError = null }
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
            try { runnerResult = client().execute(language, code, stdin) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { runnerError = e.message ?: "隔离执行失败" }
            finally { actionBusy = false }
        }
    }
}
