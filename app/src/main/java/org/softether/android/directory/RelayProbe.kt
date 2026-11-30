package org.softether.android.directory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

internal data class RelayLatency(val tcp: Long?, val udp: Long?)

internal object RelayProbe {
    private const val TIMEOUT_MS = 1_800
    private const val NAT_PORT = 5004
    private const val NAT_OP = "nat_t_connect_request"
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
            val port = directPort ?: discoverPort(socket, ip)
            if (port == null) return@use null
            // SoftEther R-UDP starts with a 20-byte nonce and 19 bytes of padding.
            // Verify the first segment against the nonce without sending VPN credentials.
            val hello = ByteArray(39).also(random::nextBytes)
            val label = "zurukko".encodeToByteArray()
            val length = ByteBuffer.allocate(4).putInt(label.size + 1).array()
            val replyKey = sha1(hello.copyOf(20) + length + label)
            val started = nowMillis()
            socket.send(DatagramPacket(hello, hello.size, ip, port))
            receive(socket, ip, port = null) { reply ->
                if (reply.size < 40) return@receive null
                val signature = reply.copyOf(20)
                replyKey.copyInto(reply)
                if (MessageDigest.isEqual(signature, sha1(reply))) {
                    (nowMillis() - started).coerceAtLeast(1)
                } else {
                    null
                }
            }
        }
    } catch (_: IOException) {
        null
    }

    // VPN Gate also lists relays without a fixed port. Ask SoftEther's NAT
    // registry for their endpoint, then measure the relay itself.
    private fun discoverPort(socket: DatagramSocket, ip: InetAddress): Int? {
        val address = ip.hostAddress ?: return null
        val shard = "%02x".format(sha1(ip.address)[1].toInt() and 0xff)
        val registryHost = "x${shard[0]}.x${shard[1]}.dev.servers.nat-traversal.softether-network.net"
        val registry = InetAddress.getAllByName(registryHost).firstOrNull { it is Inet4Address } ?: return null
        val id = random.nextLong()
        var cookie = 0L
        // Send the subsequent probe from the same local port used for NAT traversal.
        repeat(2) {
            val request = natRequest(address, id, cookie)
            socket.send(DatagramPacket(request, request.size, registry, NAT_PORT))
            val fields = receive(socket, registry, NAT_PORT, ::readPack)
            if (fields["tran_id"] == id && fields["opcode"] == NAT_OP && fields["ok"] == 1) {
                // Accept only the public directory's original IP.
                if (fields["result_ip"] != address) return null
                return (fields["result_port"] as? Int)?.takeIf { it in 1..65535 }
            }
            val challenge = fields["cookie"] as? Long
            if (challenge == null || challenge == 0L || challenge == cookie) return null
            cookie = challenge
        }
        return null
    }

    private fun natRequest(address: String, id: Long, cookie: Long): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { stream ->
            val fields = mapOf("opcode" to NAT_OP, "tran_id" to id, "dest_ip" to address,
                "cookie" to cookie, "hint" to "udp", "target_hostname" to address,
                "svc_name" to "SoftEther_VPN", "nat_traversal_version" to 1)
            stream.writeInt(fields.size)
            for ((key, value) in fields) {
                stream.writeInt(key.length + 1)
                stream.writeBytes(key)
                stream.writeInt(when (value) { is Int -> 0; is Long -> 4; else -> 2 })
                stream.writeInt(1)
                when (value) {
                    is Int -> stream.writeInt(value)
                    is Long -> stream.writeLong(value)
                    is String -> {
                        stream.writeInt(value.length)
                        stream.writeBytes(value)
                    }
                }
            }
        }
        return output.toByteArray()
    }

    private fun readPack(bytes: ByteArray): Map<String, Any>? = runCatching {
        val input = ByteBuffer.wrap(bytes)
        fun readBytes(size: Int): ByteArray {
            require(size in 0..input.remaining())
            return ByteArray(size).also(input::get)
        }
        val count = input.int
        require(count in 1..32)
        buildMap {
            repeat(count) {
                val name = readBytes(input.int - 1).decodeToString()
                val type = input.int
                val values = input.int
                require(values in 1..32)
                repeat(values) { index ->
                    val value = when (type) {
                        0 -> input.int
                        1, 2, 3 -> readBytes(input.int).decodeToString()
                        4 -> input.long
                        else -> error("Unknown SoftEther PACK type")
                    }
                    if (index == 0) put(name, value)
                }
            }
        }
    }.getOrNull()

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

    private fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes)

    private fun nowMillis() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
}
