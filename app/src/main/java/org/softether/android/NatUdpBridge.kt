package org.softether.android

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector

// The pinned engine accepts an explicit UDP endpoint but cannot take an existing socket.
// Keep the registry socket for the tunnel so the NAT mapping survives the handshake.
internal class NatUdpBridge(
    private val remote: DatagramChannel,
    private val endpoint: InetSocketAddress,
) : Closeable {
    private val local = DatagramChannel.open()
    private val selector: Selector
    private val thread: Thread
    val localPort: Int

    @Volatile var failure: IOException? = null
        private set

    init {
        try {
            local.bind(InetSocketAddress(InetAddress.getByName(LOOPBACK), 0))
            localPort = (local.localAddress as InetSocketAddress).port
            remote.configureBlocking(false)
            local.configureBlocking(false)
            selector = Selector.open()
            try {
                remote.register(selector, SelectionKey.OP_READ)
                local.register(selector, SelectionKey.OP_READ)
                thread = Thread(::forward, "SoftEther UDP").apply { start() }
            } catch (failure: Exception) {
                selector.close()
                throw failure
            }
        } catch (failure: Exception) {
            local.close()
            throw failure
        }
    }

    private fun forward() {
        val buffer = ByteBuffer.allocateDirect(65_507)
        var nativePeer: InetSocketAddress? = null
        var replyKey: ByteArray? = null
        var relayPeer = endpoint
        var relayConfirmed = false
        try {
            while (local.isOpen) {
                selector.select()
                val ready = selector.selectedKeys().iterator()
                while (ready.hasNext()) {
                    val socket = ready.next().channel() as DatagramChannel
                    ready.remove()
                    buffer.clear()
                    val sender = socket.receive(buffer) as? InetSocketAddress ?: continue
                    buffer.flip()

                    if (socket === local) {
                        if (nativePeer == null && buffer.remaining() == RudpHandshake.HELLO_SIZE) {
                            nativePeer = sender
                            val nonce = ByteArray(RudpHandshake.NONCE_SIZE)
                            buffer.get(nonce)
                            buffer.rewind()
                            replyKey = RudpHandshake.replyKey(nonce)
                        }
                        if (sender == nativePeer) remote.send(buffer, relayPeer)
                    } else {
                        if (sender.address != endpoint.address) continue
                        if (!relayConfirmed && buffer.remaining() < RudpHandshake.NONCE_SIZE) {
                            // SoftEther allows a short hole-punch datagram to announce a mapped port.
                            relayPeer = sender
                            continue
                        }
                        val client = nativePeer ?: continue
                        if ((!relayConfirmed || sender != relayPeer) && buffer.remaining() >= RudpHandshake.MIN_REPLY_SIZE) {
                            val candidate = ByteArray(buffer.remaining())
                            buffer.get(candidate)
                            buffer.rewind()
                            if (RudpHandshake.matchesReply(candidate, requireNotNull(replyKey))) {
                                relayPeer = sender
                                relayConfirmed = true
                            }
                        }
                        if (sender == relayPeer) local.send(buffer, client)
                    }
                }
            }
        } catch (error: IOException) {
            if (local.isOpen) failure = error
        }
    }

    override fun close() {
        local.close()
        selector.wakeup()
        try {
            thread.join()
        } finally {
            selector.close()
        }
    }

    companion object {
        const val LOOPBACK = "127.0.0.1"
    }
}
