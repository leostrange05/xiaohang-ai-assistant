package edu.xiaohang.assistant.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.xiaohang.assistant.workflow.CourseExamples
import edu.xiaohang.assistant.workflow.ExampleWorkflow
import edu.xiaohang.assistant.workflow.StageResult
import edu.xiaohang.assistant.workflow.TaskInput
import edu.xiaohang.assistant.workflow.WorkflowGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class AssistantViewModel : ViewModel() {
    // B owns the real workflow; this gateway is an explicitly labelled UI fixture.
    private val workflow: WorkflowGateway = ExampleWorkflow()

    var requirement by mutableStateOf("")
    var language by mutableStateOf("C")
    var constraints by mutableStateOf("")
    var existingCode by mutableStateOf("")
    var examples by mutableStateOf("")
    var showThoughtFirst by mutableStateOf(true)
    var feedback by mutableStateOf("")

    var results by mutableStateOf<List<StageResult>>(emptyList())
        private set
    var submittedInput by mutableStateOf<TaskInput?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun hasDraft() = requirement.isNotBlank() || constraints.isNotBlank() || existingCode.isNotBlank() || examples.isNotBlank()

    fun loadExample(chosenLanguage: String) {
        language = chosenLanguage
        requirement = if (chosenLanguage == "C") CourseExamples.C_REQUIREMENT else CourseExamples.PYTHON_REQUIREMENT
        constraints = if (chosenLanguage == "C") CourseExamples.C_CONSTRAINTS else CourseExamples.PYTHON_CONSTRAINTS
        existingCode = ""
        examples = ""
        error = null
    }

    fun runExample(onSuccess: () -> Unit) {
        if (busy) return
        if (requirement.isBlank()) {
            error = "请先描述你的编程问题"
            return
        }
        if (listOf(requirement, constraints, existingCode, examples).any { it.length > 8000 }) {
            error = "单项内容请控制在 8000 字以内"
            return
        }
        error = null
        val input = TaskInput(requirement.trim(), language, constraints.trim(), existingCode, examples, showThoughtFirst)
        busy = true
        viewModelScope.launch {
            try {
                val response = workflow.run(input)
                submittedInput = input
                results = response
                feedback = ""
                onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "示例暂时无法打开，请重试"
            } finally {
                busy = false
            }
        }
    }
}
