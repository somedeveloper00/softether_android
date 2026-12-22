package org.softether.android.directory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    private const val TIMEOUT_MS = 30_000
    private const val HELLO_RETRY_MS = 200L // SoftEther RUDP_RESEND_TIMER
    private val random = SecureRandom()
    @OptIn(ExperimentalCoroutinesApi::class)
    private val dispatcher = Dispatchers.IO.limitedParallelism(24)

    suspend fun directUdp(
        relay: Relay,
        timeoutMs: Int = TIMEOUT_MS,
        checkActive: () -> Unit = {},
    ): Long? = withContext(dispatcher) {
        val port = relay.udpPort ?: return@withContext null
        val context = currentCoroutineContext()
        measureUdp(timeoutMs, { context.ensureActive(); checkActive() }) { InetSocketAddress(address(relay), port) }
    }

    private fun address(relay: Relay) =
        InetAddress.getByAddress(relay.ip.split('.').map { it.toInt().toByte() }.toByteArray())

    suspend fun measure(
        relay: Relay,
        timeoutMs: Int = TIMEOUT_MS,
        discoverUdp: (DatagramSocket, InetAddress, Int, () -> Unit) -> InetSocketAddress = { socket, ip, timeout, checkActive ->
            NatTraversal.discover(socket, ip, timeout, checkActive)
        },
    ): RelayLatency = coroutineScope {
        val ip = address(relay)
        val tcp = async(dispatcher) { relay.tcp?.let { tcp(ip, it, timeoutMs) } }
        val udp = async(dispatcher) {
            if (relay.udp) {
                val directTimeout = if (relay.udpPort == null) 0 else (timeoutMs / 2).coerceAtLeast(1)
                val fallbackTimeout = (timeoutMs - directTimeout).coerceAtLeast(1)
                withTimeoutOrNull(timeoutMs.toLong()) {
                    val context = currentCoroutineContext()
                    val checkActive = { context.ensureActive() }
                    (if (directTimeout > 0) directUdp(relay, directTimeout, checkActive) else null)
                        ?: measureUdp(fallbackTimeout, checkActive) {
                            discoverUdp(it, ip, fallbackTimeout, checkActive)
                        }
                }
            } else {
                null
            }
        }
        RelayLatency(tcp.await(), udp.await())
    }

    private fun tcp(ip: InetAddress, port: Int, timeoutMs: Int): Long? = try {
        Socket().use {
            val started = nowMillis()
            it.connect(InetSocketAddress(ip, port), timeoutMs)
            (nowMillis() - started).coerceAtLeast(1)
        }
    } catch (_: IOException) {
        null
    }

    private fun measureUdp(
        timeoutMs: Int,
        checkActive: () -> Unit = {},
        resolve: (DatagramSocket) -> InetSocketAddress,
    ): Long? = try {
        DatagramSocket().use { socket ->
            checkActive()
            var endpoint = resolve(socket)
            // Verify the first segment against the nonce without sending VPN credentials.
            val nonce = ByteArray(RudpHandshake.NONCE_SIZE).also(random::nextBytes)
            val replyKey = RudpHandshake.replyKey(nonce)
            fun sendHello() {
                val hello = RudpHandshake.buildWindowsHello(nonce, random)
                socket.send(DatagramPacket(hello, hello.size, endpoint))
            }
            val started = nowMillis()
            var nextHello = started
            val packet = DatagramPacket(ByteArray(4096), 4096)
            val deadline = started + timeoutMs
            while (true) {
                checkActive()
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
