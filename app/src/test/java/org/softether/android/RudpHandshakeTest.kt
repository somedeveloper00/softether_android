package org.softether.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RudpHandshakeTest {
    @Test fun matchesWindowsBuild9807HandshakeVector() {
        val nonce = ByteArray(RudpHandshake.NONCE_SIZE) { it.toByte() }
        val key = "dc779b2ea583d5e31aa0fe31b730fee8f5a3297b".hex()
        val signature = "3f45b0f6fe04b6af2ff842102b149ef5e18ba2f5".hex()
        assertArrayEquals(key, RudpHandshake.replyKey(nonce))

        val reply = ByteArray(80)
        signature.copyInto(reply)
        assertTrue(RudpHandshake.matchesReply(reply, key))
        assertArrayEquals("validation must not modify the datagram", signature, reply.copyOf(signature.size))

        reply[reply.lastIndex] = 1
        assertFalse(RudpHandshake.matchesReply(reply, key))
    }

    @Test fun rejectsInvalidHandshakeKeySizes() {
        assertThrows(IllegalArgumentException::class.java) { RudpHandshake.replyKey(ByteArray(19)) }
        assertThrows(IllegalArgumentException::class.java) {
            RudpHandshake.matchesReply(ByteArray(RudpHandshake.MIN_REPLY_SIZE), ByteArray(19))
        }
    }

    private fun String.hex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
