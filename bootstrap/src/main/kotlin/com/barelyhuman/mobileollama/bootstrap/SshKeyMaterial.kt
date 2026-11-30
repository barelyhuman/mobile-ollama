package com.barelyhuman.mobileollama.bootstrap

import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64

/**
 * An RSA key the app makes for itself, in the text formats OpenSSH and cloud-init use. RSA because the Android
 * platform can generate it on every supported version (Ed25519 only from Android 13).
 *
 * Two uses when the app creates a machine: a one-time login key (the public line goes in authorized_keys), and
 * the server's host key (the app picks it, so it knows exactly which key to expect and nothing has to be
 * compared by eye).
 */
class SshKeyMaterial(val keyPair: KeyPair) {
    private val pub = keyPair.public as RSAPublicKey
    private val priv = keyPair.private as RSAPrivateCrtKey

    /** The public key in OpenSSH's wire format. */
    val publicBlob: ByteArray get() = sshString("ssh-rsa".toByteArray()) + sshString(pub.publicExponent.toByteArray()) + sshString(pub.modulus.toByteArray())

    /** `ssh-rsa AAAA... comment`, as it appears in authorized_keys and ssh_host_rsa_key.pub. */
    fun publicKeyLine(comment: String = ""): String =
        "ssh-rsa " + Base64.getEncoder().encodeToString(publicBlob) + if (comment.isEmpty()) "" else " $comment"

    /** `SHA256:...`, the format SSH clients print and [SshShell] reports. */
    val fingerprint: String get() = SshShell.fingerprint(publicBlob)

    /** The private key as a traditional PEM (`BEGIN RSA PRIVATE KEY`), which sshd and cloud-init both accept. */
    fun privateKeyPem(): String {
        val body = derSequence(
            derInteger(BigInteger.ZERO), derInteger(priv.modulus), derInteger(priv.publicExponent), derInteger(priv.privateExponent),
            derInteger(priv.primeP), derInteger(priv.primeQ), derInteger(priv.primeExponentP), derInteger(priv.primeExponentQ), derInteger(priv.crtCoefficient),
        )
        val lines = Base64.getEncoder().encodeToString(body).chunked(64).joinToString("\n")
        return "-----BEGIN RSA PRIVATE KEY-----\n$lines\n-----END RSA PRIVATE KEY-----\n"
    }

    override fun toString() = "SshKeyMaterial($fingerprint)" // never print the private half

    companion object {
        fun generate(bits: Int = 3072): SshKeyMaterial =
            SshKeyMaterial(KeyPairGenerator.getInstance("RSA").apply { initialize(bits) }.generateKeyPair())

        private fun sshString(bytes: ByteArray): ByteArray {
            val n = bytes.size
            return byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + bytes
        }

        private fun derSequence(vararg parts: ByteArray) = der(0x30, parts.fold(ByteArray(0)) { acc, p -> acc + p })
        private fun derInteger(value: BigInteger) = der(0x02, value.toByteArray())

        private fun der(tag: Int, body: ByteArray): ByteArray {
            val length = if (body.size < 128) byteArrayOf(body.size.toByte()) else {
                val bytes = BigInteger.valueOf(body.size.toLong()).toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
                byteArrayOf((0x80 or bytes.size).toByte()) + bytes
            }
            return byteArrayOf(tag.toByte()) + length + body
        }
    }
}
