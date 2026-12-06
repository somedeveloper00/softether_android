package org.softether.android.directory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import org.softether.android.NatTraversal
import org.softether.android.RudpHandshake

internal data class RelayLatency(val tcp: Long?, val udp: Long?)

internal object RelayProbe {
    private const val TIMEOUT_MS = 1_800
    private val random = SecureRandom()
    @OptIn(ExperimentalCoroutinesApi::class)
    private val dispatcher = Dispatchers.IO.limitedParallelism(24)

    suspend fun measure(relay: Relay): RelayLatency = coroutineScope {
        val ip = InetAddress.getByAddress(relay.ip.split('.').map { it.toInt().toByte() }.toByteArray())
        val tcp = async(dispatcher) { relay.tcp?.let { tcp(ip, it) } }
        val udp = async(dispatcher) { if (relay.udp) udp(ip, relay.udpPort) else null }
        RelayLatency(tcp.await(), udp.await())
    }

    private fun tcp(ip: InetAddress, port: Int): Long? = try {
        Socket().use {
            val started = nowMillis()
            it.connect(InetSocketAddress(ip, port), TIMEOUT_MS)
            (nowMillis() - started).coerceAtLeast(1)
        }
    } catch (_: IOException) {
        null
    }

    private fun udp(ip: InetAddress, directPort: Int?): Long? = try {
        DatagramSocket().use { socket ->
            val port = directPort ?: NatTraversal.discover(socket, ip, TIMEOUT_MS).port
            // SoftEther R-UDP starts with a 20-byte nonce and 19 bytes of padding.
            // Verify the first segment against the nonce without sending VPN credentials.
            val hello = ByteArray(RudpHandshake.HELLO_SIZE).also(random::nextBytes)
            val replyKey = RudpHandshake.replyKey(hello.copyOf(RudpHandshake.NONCE_SIZE))
            val started = nowMillis()
            socket.send(DatagramPacket(hello, hello.size, ip, port))
            receive(socket, ip, port = null) { reply ->
                (nowMillis() - started).coerceAtLeast(1).takeIf { RudpHandshake.matchesReply(reply, replyKey) }
            }
        }
    } catch (_: IOException) {
        null
    }

    private fun <T : Any> receive(
        socket: DatagramSocket, address: InetAddress, port: Int?, parse: (ByteArray) -> T?,
    ): T {
        val packet = DatagramPacket(ByteArray(4096), 4096)
        val deadline = nowMillis() + TIMEOUT_MS
        while (true) {
            val remaining = deadline - nowMillis()
            if (remaining <= 0) throw SocketTimeoutException()
            socket.soTimeout = remaining.toInt()
            packet.length = packet.data.size
            socket.receive(packet)
            if (packet.address == address && (port == null || packet.port == port)) {
                parse(packet.data.copyOf(packet.length))?.let { return it }
            }
        }
    }

    private fun nowMillis() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
}
