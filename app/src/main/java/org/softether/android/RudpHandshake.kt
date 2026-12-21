package org.softether.android

import java.security.MessageDigest

internal object RudpHandshake {
    const val HELLO_SIZE = 39
    const val NONCE_SIZE = 20
    const val MIN_REPLY_SIZE = 40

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
