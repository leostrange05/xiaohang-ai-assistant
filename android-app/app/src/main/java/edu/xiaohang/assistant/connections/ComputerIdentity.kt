package edu.xiaohang.assistant.connections

import android.annotation.SuppressLint
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** A QR pins one computer's certificate; public model APIs retain normal OS trust. */
internal object ComputerIdentity {
    fun fingerprint(cert: X509Certificate): String = MessageDigest.getInstance("SHA-256")
        .digest(cert.encoded).joinToString("") { "%02x".format(it.toInt() and 255) }

    // Intentional out-of-band identity: checks the exact DER fingerprint and validity.
    // Scoped to a single computer connection; wrong-certificate and expiry tests cover rejection.
    @SuppressLint("CustomX509TrustManager")
    fun configure(connection: HttpsURLConnection, expected: String) {
        if (!expected.matches(Regex("[a-f0-9]{64}"))) throw AccessFailure("invalid_identity", "电脑身份信息无效，请重新扫码")
        fun check(cert: X509Certificate) {
            cert.checkValidity()
            if (!MessageDigest.isEqual(fingerprint(cert).toByteArray(), expected.toByteArray())) {
                throw CertificateException("Computer identity changed")
            }
        }
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client certificates are not supported")
            }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                check(chain?.firstOrNull() ?: throw CertificateException("Missing certificate"))
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        connection.sslSocketFactory = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trust), null)
        }.socketFactory
        val host = connection.url.host
        // Identity is the exact certificate scanned on the PC, not a changing hotspot IP.
        connection.hostnameVerifier = javax.net.ssl.HostnameVerifier { requestedHost, session ->
            requestedHost == host && runCatching {
                check(session.peerCertificates.first() as X509Certificate)
            }.isSuccess
        }
    }
}
