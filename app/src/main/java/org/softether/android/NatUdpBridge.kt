package org.softether.android

import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

// The pinned engine can dial a loopback port but cannot adopt an existing socket.
// Preserve the NAT-T socket while the native core performs SoftEther's hello /
// signed-segment handshake, trimming 5.2.5191's fixed 39-byte hellos to Windows
// build 9807's 20..38-byte range. A short datagram can move the relay port only
// before that signature confirms the session. Afterwards R-UDP passes through
// unchanged: the native core owns ACKs, retransmission, keepalive and teardown.
// The service owns the outer socket until both forwarding threads have stopped.
internal class NatUdpBridge(
    private val remote: UdpTransport,
    private val endpoint: InetSocketAddress,
) : Closeable {
    private class Peer(val address: InetSocketAddress, val nonce: ByteArray, val key: ByteArray)

    private val local = DatagramSocket(0, InetAddress.getByName(LOOPBACK))
    val localPort = local.localPort
    @Volatile private var nativePeer: Peer? = null
    @Volatile private var relayPeer = endpoint
    @Volatile private var confirmed = false
    @Volatile var failure: IOException? = null
        private set

    private val outbound = Thread({ forward(::sendToRelay) }, "SoftEther UDP send")
    private val inbound = Thread({ forward(::sendToClient) }, "SoftEther UDP receive")

    init {
        try {
            outbound.start()
            inbound.start()
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    private fun forward(run: () -> Unit) {
        try {
            run()
        } catch (error: IOException) {
            if (!local.isClosed) failure = error
            local.close()
        }
    }

    private fun sendToRelay() {
        val packet = DatagramPacket(ByteArray(MAX_PAYLOAD), MAX_PAYLOAD)
        while (!local.isClosed) {
            packet.length = MAX_PAYLOAD
            local.receive(packet)
            val sender = packet.socketAddress as InetSocketAddress
            var peer = nativePeer
            if (peer == null && RudpHandshake.isClientHello(packet.length)) {
                val nonce = packet.data.copyOf(RudpHandshake.NONCE_SIZE)
                peer = Peer(sender, nonce, RudpHandshake.replyKey(nonce))
                nativePeer = peer
            }
            if (sender != peer?.address) continue
            if (!confirmed && packet.length == RudpHandshake.HELLO_SIZE &&
                RudpHandshake.hasNonce(packet.data, packet.length, peer.nonce)
            ) {
                packet.length = RudpHandshake.windowsHelloLength()
            }
            packet.socketAddress = relayPeer
            remote.send(packet)
        }
    }

    private fun sendToClient() {
        val packet = DatagramPacket(ByteArray(MAX_PAYLOAD), MAX_PAYLOAD)
        while (!local.isClosed) {
            if (!remote.receive(packet, 200) || packet.address != endpoint.address) continue
            val sender = packet.socketAddress as InetSocketAddress
            if (!confirmed && packet.length < RudpHandshake.NONCE_SIZE) {
                relayPeer = sender
                continue
            }
            val client = nativePeer ?: continue
            if (!confirmed || sender != relayPeer) {
                if (packet.length < RudpHandshake.MIN_REPLY_SIZE ||
                    !RudpHandshake.matchesReply(packet.data.copyOf(packet.length), client.key)
                ) continue
                relayPeer = sender
                confirmed = true
            }
            packet.socketAddress = client.address
            local.send(packet)
        }
    }

    override fun close() {
        local.close()
        var interrupted = false
        for (thread in listOf(outbound, inbound)) {
            while (thread.isAlive) {
                try {
                    thread.join()
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    companion object {
        const val LOOPBACK = "127.0.0.1"
        private const val MAX_PAYLOAD = 65_507
    }
}
