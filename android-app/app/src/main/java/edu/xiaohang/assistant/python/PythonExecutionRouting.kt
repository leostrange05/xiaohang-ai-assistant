package edu.xiaohang.assistant.python

import edu.xiaohang.assistant.network.ExecutionResult
import java.io.IOException
import kotlinx.coroutines.CancellationException

/** Raised only before user code is dispatched to the local worker. */
class LocalPythonUnavailable(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Never retry a program that may already have started locally. */
suspend fun runPythonWithFallback(
    knownIssue: String?,
    runLocal: suspend () -> ExecutionResult,
    onFallback: (String) -> Unit,
    runRemote: suspend () -> ExecutionResult,
): ExecutionResult {
    val reason = if (knownIssue != null) knownIssue else try {
        return runLocal()
    } catch (e: LocalPythonUnavailable) {
        e.message?.takeIf { it.isNotBlank() } ?: "本机 Python 环境不可用"
    }
    onFallback(reason)
    try {
        val result = runRemote()
        return result.copy(limits = "电脑隔离运行 · ${result.limits}")
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        val detail = (e.message ?: "电脑运行服务不可用").trim().trimEnd('。', '.', '！', '!', '？', '?')
        val prefix = if (reason == "已选择电脑运行") "电脑运行失败" else "$reason，自动切换电脑运行失败"
        throw IOException("$prefix：$detail。请检查电脑绑定、网络和 Docker 运行服务。", e)
    }
}
