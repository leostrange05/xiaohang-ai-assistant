package edu.xiaohang.assistant.connections

import edu.xiaohang.assistant.network.ModelRequest
import edu.xiaohang.assistant.workflow.RealWorkflow
import edu.xiaohang.assistant.workflow.TaskInput
import edu.xiaohang.assistant.workflow.emptyStages
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class CrossLanguageContractTest {
    @Test fun existingWorkflowCallsActualPythonServiceWithHybridRouting() = runBlocking {
        val url = System.getenv("XH_CONTRACT_URL")
        assumeTrue("Start tests/serve_access_fixture.py for this integration test", !url.isNullOrBlank())
        val client = AccessClient(AccessConfig(mode = AccessMode.HYBRID,
            computerBaseUrl = url.orEmpty(), computerToken = "team-token"))
        assertTrue(client.capabilities().hybridConfigured)
        val stages = RealWorkflow(client).run(TaskInput("输出 1", "Python", "标准库"), emptyStages(), 0) {}
        assertTrue(stages.joinToString { it.content }, stages.all { it.status == "succeeded" })
        for (stage in stages) {
            val meta = JSONObject(stage.raw).getJSONObject("_xh_meta")
            assertEquals(if (stage.roleCode == "reviewer") "qwen4b-fixture" else "deepseek-fixture", meta.getString("model"))
            assertEquals("hybrid", meta.getString("mode"))
        }
        val debug = client.request(ModelRequest("debugger", "Python", "解释报错",
            """{"current_code":"print(1)","feedback":"输出不符","previous_stages":{}}"""))
        assertEquals("deepseek-fixture", JSONObject(debug.content).getJSONObject("_xh_meta").getString("model"))
    }
}
