package edu.xiaohang.assistant.connections

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import edu.xiaohang.assistant.network.ModelRequest
import edu.xiaohang.assistant.workflow.RealWorkflow
import edu.xiaohang.assistant.workflow.TaskInput
import edu.xiaohang.assistant.workflow.emptyStages
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class CrossLanguageContractTest {
    @Test fun scanActualPythonQrPairOverTlsAndRunAssignedWorkflow() = runBlocking {
        val metadataPath = System.getenv("XH_PAIRING_FIXTURE")
        assumeTrue("Start tests/serve_pairing_fixture.py for this integration test", !metadataPath.isNullOrBlank())
        val metadata = JSONObject(File(metadataPath.orEmpty()).readText())
        val base = metadata.getString("url")
        val pin = metadata.getString("pin")
        val http = JsonTransport()
        val issued = http.send(base, "_fixture/issue", "fixture-control", JSONObject(), computer = true, certificatePin = pin)
        // Decode Python's actual QR matrix with the same ZXing decoder used by the phone.
        val matrix = issued.getJSONArray("matrix")
        val side = matrix.length() * 5
        val pixels = IntArray(side * side) { offset ->
            if (matrix.getJSONArray(offset / side / 5).getBoolean(offset % side / 5)) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
        // This is an exact synthetic grid, not a camera frame. Test payload decoding
        // separately from the perspective/finder detection that needs a physical camera.
        val scanned = QRCodeReader().decode(bitmap, mapOf(DecodeHintType.PURE_BARCODE to true)).text
        assertEquals(issued.getString("payload"), scanned)
        val bound = PairingClient(http).pair(scanned, "Android contract phone", AccessConfig())
        assertTrue(bound.paired)
        val client = AccessClient(bound, http)
        assertEquals("hybrid", client.devicePolicy().profile)
        val stages = RealWorkflow(client).run(TaskInput("输出 1", "Python", "标准库"), emptyStages(), 0) {}
        assertTrue(stages.joinToString { it.content }, stages.all { it.status == "succeeded" })
        for (stage in stages) {
            val meta = JSONObject(stage.raw).getJSONObject("_xh_meta")
            assertEquals("managed", meta.getString("mode"))
            assertEquals("hybrid", meta.getString("profile"))
            assertEquals(if (stage.roleCode == "reviewer") "qwen4b-fixture" else "deepseek-fixture", meta.getString("model"))
        }
        http.send(base, "_fixture/policy", "fixture-control",
            JSONObject().put("id", bound.deviceId).put("profile", "cloud"), computer = true, certificatePin = pin)
        val review = ModelRequest("reviewer", "Python", "审查", """{"code":"print(1)"}""")
        val failed = assertThrows(AccessFailure::class.java) { runBlocking { client.request(review) } }
        assertEquals("policy_changed", failed.code)
        val fresh = AccessClient(bound, http).request(review)
        assertEquals("deepseek", JSONObject(fresh.content).getJSONObject("_xh_meta").getString("provider"))
    }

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
