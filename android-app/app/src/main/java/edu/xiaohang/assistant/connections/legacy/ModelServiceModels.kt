package edu.xiaohang.assistant.connections.legacy

import java.io.IOException

data class ModelRequest(
    val role: String,
    val language: String,
    val instruction: String,
    val context: String = "",
    val constraints: List<String> = emptyList(),
    val maxTokens: Int = 1024,
    val temperature: Double = 0.2,
)

data class DebugRequest(
    val language: String,
    val code: String,
    val errorMessage: String = "",
    val testOutput: String = "",
    val requirements: String = "",
    val constraints: List<String> = emptyList(),
    val maxTokens: Int = 1024,
    val temperature: Double = 0.2,
)

data class TokenUsage(val promptTokens: Long, val completionTokens: Long, val totalTokens: Long)

data class ModelResponse(
    val content: String,
    val finishReason: String,
    val requestId: String,
    val role: String,
    val source: String,
    val model: String,
    val usage: TokenUsage?,
    val codeExecuted: Boolean = false,
)

data class DebugFeedback(
    val diagnosis: String,
    val evidence: List<String>,
    val suggestions: List<String>,
    val verificationSteps: List<String>,
    val suggestedCode: String?,
)

data class DebugResponse(val response: ModelResponse, val feedback: DebugFeedback)

class ModelServiceException(
    val code: String,
    message: String,
    val retryable: Boolean,
    val requestId: String? = null,
    val httpStatus: Int? = null,
) : IOException(message)
