package org.softether.android

import java.security.MessageDigest

internal object RudpHandshake {
    const val HELLO_SIZE = 39
    const val NONCE_SIZE = 20
    const val MIN_REPLY_SIZE = 40

    fun replyKey(nonce: ByteArray): ByteArray =
        sha1(nonce + byteArrayOf(0, 0, 0, 8) + "zurukko".encodeToByteArray())

    fun matchesReply(reply: ByteArray, key: ByteArray): Boolean {
        if (reply.size < MIN_REPLY_SIZE) return false
        val signature = reply.copyOf(NONCE_SIZE)
        key.copyInto(reply)
        return MessageDigest.isEqual(signature, sha1(reply))
    }

    private fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes)
}
