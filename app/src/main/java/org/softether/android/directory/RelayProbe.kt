package org.softether.android.directory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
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
    private const val HELLO_RETRY_MS = 200L // SoftEther RUDP_RESEND_TIMER
    private val random = SecureRandom()
    @OptIn(ExperimentalCoroutinesApi::class)
    private val dispatcher = Dispatchers.IO.limitedParallelism(24)

    suspend fun directUdp(relay: Relay): Long? = withContext(dispatcher) {
        val port = relay.udpPort ?: return@withContext null
        measureUdp { InetSocketAddress(address(relay), port) }
    }

    private fun address(relay: Relay) =
        InetAddress.getByAddress(relay.ip.split('.').map { it.toInt().toByte() }.toByteArray())

    suspend fun measure(
        relay: Relay,
        discoverUdp: (DatagramSocket, InetAddress) -> InetSocketAddress = { socket, ip ->
            NatTraversal.discover(socket, ip, TIMEOUT_MS)
        },
    ): RelayLatency = coroutineScope {
        val ip = address(relay)
        val tcp = async(dispatcher) { relay.tcp?.let { tcp(ip, it) } }
        val udp = async(dispatcher) {
            if (relay.udp) {
                directUdp(relay) ?: measureUdp { discoverUdp(it, ip) }
            } else {
                null
            }
        }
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

    private fun measureUdp(resolve: (DatagramSocket) -> InetSocketAddress): Long? = try {
        DatagramSocket().use { socket ->
            var endpoint = resolve(socket)
            // Verify the first segment against the nonce without sending VPN credentials.
            val hello = ByteArray(RudpHandshake.HELLO_SIZE).also(random::nextBytes)
            val replyKey = RudpHandshake.replyKey(hello.copyOf(RudpHandshake.NONCE_SIZE))
            fun sendHello() = socket.send(DatagramPacket(hello, hello.size, endpoint))
            val started = nowMillis()
            var nextHello = started
            val packet = DatagramPacket(ByteArray(4096), 4096)
            val deadline = started + TIMEOUT_MS
            while (true) {
                val now = nowMillis()
                val remaining = deadline - now
                if (remaining <= 0) throw SocketTimeoutException()
                if (now >= nextHello) {
                    sendHello()
                    nextHello = now + HELLO_RETRY_MS
                }
                socket.soTimeout = minOf(remaining, nextHello - now).toInt()
                packet.length = packet.data.size
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                if (packet.address != endpoint.address) continue
                if (packet.length < RudpHandshake.NONCE_SIZE && packet.socketAddress != endpoint) {
                    endpoint = InetSocketAddress(endpoint.address, packet.port)
                    sendHello()
                }
                if (packet.length >= RudpHandshake.MIN_REPLY_SIZE &&
                    RudpHandshake.matchesReply(packet.data.copyOf(packet.length), replyKey)
                ) break
            }
            (nowMillis() - started).coerceAtLeast(1)
        }
    } catch (_: IOException) {
        null
    }

    private fun nowMillis() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
}
