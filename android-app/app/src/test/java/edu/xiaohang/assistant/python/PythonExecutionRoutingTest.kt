package edu.xiaohang.assistant.python

import edu.xiaohang.assistant.network.ExecutionResult
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PythonExecutionRoutingTest {
    private val result = ExecutionResult("finished", "ok", "", 0, "测试限制")

    @Test fun supportedDeviceUsesLocalWithoutSendingToComputer() = runBlocking {
        var sent = false
        val actual = runPythonWithFallback(null, { result }, { fail("unexpected fallback") }, { sent = true; result })
        assertEquals(result, actual)
        assertFalse(sent)
    }

    @Test fun unsupportedDeviceSkipsLocalAndMarksRemoteResult() = runBlocking {
        var attempted = false
        var reported = ""
        val actual = runPythonWithFallback("系统不支持", { attempted = true; result }, { reported = it }, { result })
        assertFalse(attempted)
        assertEquals("系统不支持", reported)
        assertTrue(actual.limits.contains("电脑隔离运行"))
        assertEquals("ok", actual.stdout)
    }

    @Test fun initializationFailureFallsBack() = runBlocking {
        var reported = ""
        val actual = runPythonWithFallback(null, { throw LocalPythonUnavailable("环境初始化失败") }, { reported = it }, { result })
        assertEquals("环境初始化失败", reported)
        assertTrue(actual.limits.contains("电脑隔离运行"))
    }

    @Test fun executionFailureDoesNotRunCodeAgainOnComputer() = runBlocking {
        var sent = false
        val error = assertThrows(IOException::class.java) {
            runBlocking { runPythonWithFallback(null, { throw IOException("运行中断") }, {}, { sent = true; result }) }
        }
        assertEquals("运行中断", error.message)
        assertFalse(sent)
    }

    @Test fun unavailableComputerExplainsHowToRecover() = runBlocking {
        val error = assertThrows(IOException::class.java) {
            runBlocking { runPythonWithFallback("系统不支持", { result }, {}, { throw IOException("未绑定") }) }
        }
        assertTrue(error.message.orEmpty().contains("系统不支持"))
        assertTrue(error.message.orEmpty().contains("未绑定"))
        assertTrue(error.message.orEmpty().contains("Docker"))
    }

    @Test fun cancellationIsNotReportedAsFallbackFailure() = runBlocking {
        assertThrows(CancellationException::class.java) {
            runBlocking { runPythonWithFallback("系统不支持", { result }, {}, { throw CancellationException("cancelled") }) }
        }
        Unit
    }
}
