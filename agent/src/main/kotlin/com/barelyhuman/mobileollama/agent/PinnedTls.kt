package com.barelyhuman.mobileollama.agent

import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Trust for a runner that has a self-signed certificate on a bare IP address: accept exactly one certificate,
 * identified by its SHA-256 fingerprint, and nothing else. The fingerprint is read over the SSH session during
 * setup, so that session's host-key check is what everything rests on. Certificate names are not checked
 * because the fingerprint already identifies the one certificate we trust.
 */
object PinnedTls {
    fun fingerprint(cert: X509Certificate): String = hex(MessageDigest.getInstance("SHA-256").digest(cert.encoded))

    /** Accepts "AB:CD:..." or "abcd..." and returns lowercase hex without colons. */
    fun normalize(fingerprint: String): String = fingerprint.trim().removePrefix("sha256 Fingerprint=").replace(":", "").lowercase()

    fun client(base: OkHttpClient, sha256: String): OkHttpClient {
        val pin = normalize(sha256)
        require(Regex("[0-9a-f]{64}").matches(pin)) { "not a SHA-256 fingerprint" }
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("client certificates are not used")
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val actual = fingerprint(chain.first())
                if (!MessageDigest.isEqual(actual.toByteArray(), pin.toByteArray())) {
                    throw CertificateException("the server's certificate does not match the one set up for this workspace")
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        return base.newBuilder().sslSocketFactory(context.socketFactory, trust).hostnameVerifier { _, _ -> true }.build()
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
