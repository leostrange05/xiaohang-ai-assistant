package edu.xiaohang.assistant.connections

import edu.xiaohang.assistant.network.ModelRequest
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

class PairingTest {
    private lateinit var server: MockWebServer
    private lateinit var certificate: HeldCertificate
    private lateinit var config: AccessConfig
    private val review = ModelRequest("reviewer", "Python", "审查", """{"code":"print(1)"}""")

    @Before fun start() {
        // Deliberately no IP SAN: the changing hotspot address is identified by a scanned certificate.
        certificate = HeldCertificate.Builder().commonName("Xiaohang Desktop").build()
        val tls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        server = MockWebServer().apply {
            useHttps(tls.sslSocketFactory(), false)
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        config = AccessConfig(mode = AccessMode.BASIC,
            computerBaseUrl = "https://127.0.0.1:${server.port}", computerToken = "xh_device_test-secret",
            computerFingerprint = ComputerIdentity.fingerprint(certificate.certificate),
            deviceId = "device-test", deviceName = "测试手机")
    }
    @After fun stop() { server.shutdown() }

    private fun qr() = JSONObject().put("type", "xiaohang-pair").put("version", 1)
        .put("base_url", config.computerBaseUrl).put("certificate_sha256", config.computerFingerprint)
        .put("code", "a".repeat(43)).put("expires_at", System.currentTimeMillis()/1000 + 300)

    private fun device(profile: String = "hybrid", revision: Int = 7) = JSONObject()
        .put("id", config.deviceId).put("name", "测试手机").put("profile", profile)
        .put("revision", revision).put("used", 0).put("quota", 100)

    private fun policy(profile: String = "hybrid") = JSONObject().put("success", true)
        .put("device", device(profile)).put("capabilities", JSONObject()
            .put("cloud_configured", true).put("hybrid_configured", true))

    private fun reply(profile: String = "hybrid", revision: Int = 7) = JSONObject().put("success", true)
        .put("source", "model").put("role", "reviewer").put("profile", profile)
        .put("provider", if (profile == "hybrid") "finetuned_4b" else "deepseek")
        .put("model", "review-model").put("code_executed", false).put("finish_reason", "completed")
        .put("content", "{\"issues\":[]}").put("request_id", "fixture-request")
        .put("device_id", config.deviceId).put("policy_version", revision)

    private fun enqueue(body: JSONObject, status: Int = 200) {
        server.enqueue(MockResponse().setResponseCode(status).setBody(body.toString()))
    }
    private fun failure(block: suspend () -> Unit): AccessFailure =
        assertThrows(AccessFailure::class.java) { runBlocking { block() } }

    @Test fun incompletePairingAndPolicyResponsesExplainHowToRecover() {
        enqueue(JSONObject().put("success", true))
        val pairingError = failure { PairingClient().pair(qr().toString(), "手机", AccessConfig()) }
        assertEquals("invalid_pairing_response", pairingError.code)
        assertTrue(pairingError.message.orEmpty().contains("重新生成配对码"))
        enqueue(JSONObject().put("success", true).put("device", device()))
        val policyError = failure { AccessClient(config).devicePolicy() }
        assertEquals("invalid_device_policy", policyError.code)
        assertTrue(policyError.message.orEmpty().contains("检查电脑服务版本"))
    }

    @Test fun qrRejectsPlainHttpWrongTypeExpiredAndEmbeddedCredentials() {
        assertEquals(config.computerFingerprint, PairingCode.parse(qr().toString()).fingerprint)
        for (invalid in listOf(qr().put("type", "unrelated"), qr().put("version", 2),
            qr().put("base_url", "http://192.168.43.2:8765"),
            qr().put("base_url", "https://user:password@example.org"),
            qr().put("base_url", "https://example.org?token=secret"),
            qr().put("certificate_sha256", "invalid"), qr().put("code", "1234"))) {
            assertThrows(AccessFailure::class.java) { PairingCode.parse(invalid.toString()) }
        }
        assertEquals("pairing_expired", assertThrows(AccessFailure::class.java) {
            PairingCode.parse(qr().put("expires_at", 1).toString())
        }.code)
        assertFalse(PairingCode.parse(qr().toString()).toString().contains("a".repeat(43)))
    }

    @Test fun scanPinsComputerAndSendsOnlyOneUseCodeAndName() = runBlocking {
        enqueue(JSONObject().put("success", true).put("device", device())
            .put("device_token", "xh_device_new-unique-secret"))
        val result = PairingClient().pair(qr().toString(), "我的手机", AccessConfig())
        assertTrue(result.paired)
        assertEquals(config.computerFingerprint, result.computerFingerprint)
        assertEquals("xh_device_new-unique-secret", result.computerToken)
        val sent = server.takeRequest()
        assertEquals("/v1/pair", sent.path)
        assertNull(sent.getHeader("Authorization"))
        val body = JSONObject(sent.body.readUtf8())
        assertEquals("我的手机", body.getString("name"))
        assertFalse(body.has("existing_token"))
        assertFalse(result.toString().contains("unique-secret"))
    }

    @Test fun rescanOnlySendsOldCredentialToSameComputerIdentity() = runBlocking {
        for (same in listOf(true, false)) {
            enqueue(JSONObject().put("device", device()).put("device_token", "xh_device_rotated"))
            val previous = if (same) config else config.copy(computerFingerprint = "0".repeat(64))
            PairingClient().pair(qr().toString(), "手机", previous)
            val body = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals(same, body.has("existing_token"))
        }
    }

    @Test fun differentCertificateIsRejectedBeforeCredentialsAreTransmitted() {
        enqueue(policy())
        val wrong = config.copy(computerFingerprint = "0".repeat(64))
        assertEquals("certificate_rejected", failure { AccessClient(wrong).devicePolicy() }.code)
        assertEquals(0, server.requestCount)
    }

    @Test fun expiredComputerCertificateIsRejectedEvenWhenFingerprintMatches() {
        val now = System.currentTimeMillis()
        val expired = HeldCertificate.Builder().commonName("Expired computer")
            .validityInterval(now - 120_000, now - 60_000).build()
        val tls = HandshakeCertificates.Builder().heldCertificate(expired).build()
        val old = MockWebServer().apply {
            useHttps(tls.sslSocketFactory(), false)
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        try {
            val invalid = config.copy(computerBaseUrl = "https://127.0.0.1:${old.port}",
                computerFingerprint = ComputerIdentity.fingerprint(expired.certificate))
            assertEquals("certificate_rejected", failure { AccessClient(invalid).devicePolicy() }.code)
            assertEquals(0, old.requestCount)
        } finally { old.shutdown() }
    }

    @Test fun basicCachesServerPolicyForWholeWorkflowAndRecordsAssignedModel() = runBlocking {
        enqueue(policy()); enqueue(reply()); enqueue(reply())
        val client = AccessClient(config)
        repeat(2) {
            val raw = JSONObject(client.request(review).content).getJSONObject("_xh_meta")
            assertEquals("managed", raw.getString("mode"))
            assertEquals("hybrid", raw.getString("profile"))
            assertEquals("finetuned_4b", raw.getString("provider"))
        }
        assertEquals("/v1/device", server.takeRequest().path)
        repeat(2) {
            val sent = server.takeRequest()
            assertEquals("Bearer ${config.computerToken}", sent.getHeader("Authorization"))
            val body = JSONObject(sent.body.readUtf8())
            assertEquals("managed", body.getString("profile"))
            assertEquals(7, body.getInt("policy_version"))
            assertFalse(body.has("model"))
        }
    }

    @Test fun policyChangeStopsCurrentWorkflowWithoutRetryOrFallback() = runBlocking {
        enqueue(policy()); enqueue(reply())
        enqueue(JSONObject().put("error", JSONObject().put("code", "policy_changed")
            .put("message", "管理员已更换模型方案，请重新开始任务。").put("retryable", false)), 409)
        val client = AccessClient(config)
        client.request(review)
        val error = failure { client.request(review) }
        assertEquals("policy_changed", error.code)
        assertFalse(error.retryable)
        assertEquals(3, server.requestCount)
    }

    @Test fun mismatchedDeviceOrPolicyInResponseIsRejected() {
        enqueue(policy()); enqueue(reply(revision = 8))
        assertEquals("wrong_policy", failure { AccessClient(config).request(review) }.code)
        enqueue(policy().put("device", device().put("id", "another-phone")))
        assertEquals("wrong_device", failure { AccessClient(config).devicePolicy() }.code)
    }

    @Test fun retryCannotMixPreviouslySavedStagesWithNewAdministratorPolicy() {
        enqueue(policy())
        val prior = JSONObject().put("_xh_meta", JSONObject().put("mode", "managed")
            .put("profile", "cloud").put("device_id", config.deviceId).put("policy_version", 6))
        val context = JSONObject().put("previous_stages", JSONObject().put("generator", prior))
        assertEquals("policy_changed", failure { AccessClient(config).request(review.copy(context = context.toString())) }.code)
        assertEquals(1, server.requestCount) // Policy lookup only; no model request or quota charge.
    }

    @Test fun advancedModeDoesNotRequirePairingOrContactComputer() = runBlocking {
        val upstream = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
        try {
            upstream.enqueue(MockResponse().setBody("""{"model":"custom-model","choices":[{"message":{"content":"{\"issues\":[]}"},"finish_reason":"stop"}]}"""))
            val direct = config.copy(mode = AccessMode.CUSTOM,
                apiBaseUrl = "http://127.0.0.1:${upstream.port}/v1", apiModel = "custom-model", apiKey = "user-api-key")
            AccessClient(direct).request(review)
            assertEquals(0, server.requestCount)
            val sent = upstream.takeRequest()
            assertEquals("Bearer user-api-key", sent.getHeader("Authorization"))
            assertFalse(sent.body.readUtf8().contains(config.computerToken))
        } finally { upstream.shutdown() }
    }

    @Test fun basicCannotUseLegacySharedTokenAsDeviceGrant() {
        val unpaired = AccessConfig(computerBaseUrl = config.computerBaseUrl, computerToken = "old-master")
        assertThrows(java.io.IOException::class.java) { unpaired.validate(false) }
        assertEquals(0, server.requestCount)
    }

    @Test fun pairedAdvancedPhoneCanRunCodeWithoutModelCredentials() = runBlocking {
        enqueue(policy())
        enqueue(JSONObject("""{"success":true,"status":"finished","stdout":"1\n","stderr":"","exit_code":0,"limits":{}}"""))
        val result = AccessClient(config.copy(mode = AccessMode.CUSTOM)).execute("Python", "print(1)", "")
        assertEquals(0, result.exitCode)
        assertEquals("/v1/device", server.takeRequest().path)
        val execution = server.takeRequest()
        assertEquals("/v1/execute", execution.path)
        assertEquals("Bearer ${config.computerToken}", execution.getHeader("Authorization"))
        assertEquals(7, JSONObject(execution.body.readUtf8()).getInt("policy_version"))
    }
}
