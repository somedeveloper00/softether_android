package org.softether.android

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Random

internal object RudpHandshake {
    const val HELLO_SIZE = 39
    const val NONCE_SIZE = 20
    const val MIN_REPLY_SIZE = 40
    const val MIN_HELLO_SIZE = NONCE_SIZE
    // Windows SoftEther 4.44 build 9807 sends 20 + (Rand32() % 19) = 20..38 bytes.
    // SoftEther 5.2.5191 hardcodes 39 bytes, which most VPN Gate paths drop.
    const val MAX_WINDOWS_HELLO_SIZE = NONCE_SIZE + 18
    private const val WINDOWS_PADDING_BOUND = 19
    private val random = SecureRandom()

    fun isClientHello(length: Int): Boolean = length in MIN_HELLO_SIZE until MIN_REPLY_SIZE

    fun windowsHelloLength(source: Random = random): Int = NONCE_SIZE + source.nextInt(WINDOWS_PADDING_BOUND)

    fun buildWindowsHello(nonce: ByteArray, source: Random = random): ByteArray {
        require(nonce.size == NONCE_SIZE)
        val hello = ByteArray(windowsHelloLength(source))
        if (hello.size > NONCE_SIZE) {
            val padding = ByteArray(hello.size - NONCE_SIZE)
            source.nextBytes(padding)
            padding.copyInto(hello, NONCE_SIZE)
        }
        nonce.copyInto(hello)
        return hello
    }

    fun hasNonce(packet: ByteArray, length: Int, nonce: ByteArray): Boolean {
        if (length < NONCE_SIZE || nonce.size != NONCE_SIZE) return false
        for (index in 0 until NONCE_SIZE) {
            if (packet[index] != nonce[index]) return false
        }
        return true
    }

    fun replyKey(nonce: ByteArray): ByteArray {
        require(nonce.size == NONCE_SIZE)
        return sha1(nonce + byteArrayOf(0, 0, 0, 8) + "zurukko".encodeToByteArray())
    }

    fun matchesReply(reply: ByteArray, key: ByteArray): Boolean {
        if (reply.size < MIN_REPLY_SIZE) return false
        require(key.size == NONCE_SIZE)
        val signature = reply.copyOf(NONCE_SIZE)
        val signed = reply.copyOf()
        key.copyInto(signed)
        return MessageDigest.isEqual(signature, sha1(signed))
    }

    private fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes)
}
