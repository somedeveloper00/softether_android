package org.softether.android

import org.softether.android.directory.GateFeed
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

internal object NatTraversal {
    private const val PORT = 5004
    private const val OPERATION = "nat_t_connect_request"
    private const val REGISTRY_DOMAIN = "softether-network.net."
    private const val ALTERNATE_REGISTRY_DOMAIN = "uxcom.jp."
    const val CONNECT_TIMEOUT_MS = 12_000
    private val random = SecureRandom()

    data class Endpoint(val address: InetSocketAddress, val sameLan: Boolean)

    open class Failure(message: String, val retryOtherRegistry: Boolean = false) : IOException(message)
    class NoEndpoint : Failure("The SoftEther UDP registry has no endpoint for this relay.", retryOtherRegistry = true)

    fun discover(
        socket: DatagramSocket,
        relay: InetAddress,
        timeoutMs: Int,
        checkActive: () -> Unit = {},
        resolve: (String) -> InetSocketAddress = { resolveRegistry(it, InetAddress::getAllByName) },
    ): InetSocketAddress = discoverEndpoint(socket, relay, timeoutMs, checkActive, resolve).address

    fun discoverEndpoint(
        socket: DatagramSocket,
        relay: InetAddress,
        timeoutMs: Int,
        checkActive: () -> Unit = {},
        resolve: (String) -> InetSocketAddress = { resolveRegistry(it, InetAddress::getAllByName) },
    ): Endpoint = discoverEndpoint(DatagramTransport(socket), relay, timeoutMs, checkActive, resolve)

    fun discover(
        socket: UdpTransport,
        relay: InetAddress,
        timeoutMs: Int,
        checkActive: () -> Unit,
        resolve: (String) -> InetSocketAddress,
    ): InetSocketAddress = discoverEndpoint(socket, relay, timeoutMs, checkActive, resolve).address

    fun discoverEndpoint(
        socket: UdpTransport,
        relay: InetAddress,
        timeoutMs: Int,
        checkActive: () -> Unit,
        resolve: (String) -> InetSocketAddress,
    ): Endpoint {
        checkActive()
        val stable = registryHostname(relay)
        try {
            return queryRegistry(socket, relay, resolve(stable), (timeoutMs / 2).coerceAtLeast(1), checkActive)
        } catch (failure: Failure) {
            if (!failure.retryOtherRegistry) throw failure
        }
        checkActive()
        val developer = stable.replace(".servers.", ".dev.servers.")
        return queryRegistry(socket, relay, resolve(developer), timeoutMs - timeoutMs / 2, checkActive)
    }

    private fun queryRegistry(
        socket: UdpTransport, relay: InetAddress, registry: InetSocketAddress,
        timeoutMs: Int, checkActive: () -> Unit,
    ): Endpoint {
        val address = requireNotNull(relay.hostAddress)
        val transaction = random.nextLong()
        var cookie = 0L
        var sendAt = 0L
        var retryMs = 200L
        var punchedPort: Int? = null
        val deadline = nowMillis() + timeoutMs
        val packet = DatagramPacket(ByteArray(4096), 4096)

        while (true) {
            checkActive()
            val now = nowMillis()
            if (now >= deadline) throw Failure("The SoftEther UDP registry did not respond in time.", retryOtherRegistry = true)
            if (now >= sendAt) {
                val request = request(address, transaction, cookie)
                socket.send(DatagramPacket(request, request.size, registry))
                sendAt = now + retryMs
                retryMs = (retryMs * 2).coerceAtMost(1_000)
            }

            val waitMs = (minOf(deadline, sendAt, now + 200) - now).coerceAtLeast(1).toInt()
            if (!socket.receive(packet, waitMs)) continue
            if (packet.socketAddress != registry) {
                // The relay can punch through the NAT before the registry reply arrives.
                if (packet.address == relay && packet.length < RudpHandshake.NONCE_SIZE) {
                    punchedPort = packet.port
                }
                continue
            }
            val reply = readPack(packet.data.copyOf(packet.length)) ?: continue

            val matchesRequest = reply["tran_id"] == transaction && reply["opcode"] == OPERATION
            if (matchesRequest) {
                if (reply["ok"] == 1) {
                    val port = reply["result_port"] as? Int
                    val resultIp = reply["result_ip"] as? String
                    if (resultIp == null || (resultIp != address && !GateFeed.publicIpv4(resultIp)) ||
                        port == null || port !in 1..65535
                    ) {
                        throw Failure("The SoftEther UDP registry returned an invalid endpoint for this relay.")
                    }
                    val sameLan = reply["same_lan"] == 1
                    // The Windows client discards the registry socket for a same-LAN result.
                    // Its punched port belongs to that old socket and must not be reused.
                    if (resultIp == address) {
                        return Endpoint(InetSocketAddress(relay, if (sameLan) port else punchedPort ?: port), sameLan)
                    }
                    val octets = resultIp.split('.').map { it.toInt().toByte() }.toByteArray()
                    return Endpoint(InetSocketAddress(InetAddress.getByAddress(octets), port), sameLan)
                }
                if (reply["multi_candidates"] == 1) {
                    throw Failure("The SoftEther UDP registry found multiple servers at this relay's address.")
                }
            }

            // The registry can challenge the source socket before returning a transaction reply.
            val challenge = reply["cookie"] as? Long
            if (challenge != null && challenge != 0L && challenge != cookie &&
                (reply["tran_id"] == null || reply["tran_id"] == transaction)
            ) {
                cookie = challenge
                sendAt = 0L
                retryMs = 200L
                continue
            }
            if (matchesRequest && reply["ok"] == 0) {
                throw NoEndpoint()
            }
        }
    }

    private fun registryHostname(relay: InetAddress): String {
        val shard = "%02x".format(MessageDigest.getInstance("SHA-1").digest(relay.address)[1].toInt() and 0xff)
        return "x${shard[0]}.x${shard[1]}.servers.nat-traversal.$REGISTRY_DOMAIN"
    }

    fun resolveRegistry(hostname: String, lookup: (String) -> Array<InetAddress>): InetSocketAddress {
        val alternate = hostname.removeSuffix(REGISTRY_DOMAIN) + ALTERNATE_REGISTRY_DOMAIN
        val address = listOf(hostname, alternate).firstNotNullOfOrNull { name ->
            try {
                lookup(name).firstOrNull { it is Inet4Address }
            } catch (_: UnknownHostException) {
                null
            }
        } ?: throw Failure("Could not resolve the SoftEther UDP registry.", retryOtherRegistry = true)
        return InetSocketAddress(address, PORT)
    }

    private fun request(address: String, id: Long, cookie: Long): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { stream ->
            val fields = mapOf("opcode" to OPERATION, "tran_id" to id, "dest_ip" to address,
                "cookie" to cookie, "target_hostname" to address, "svc_name" to "SoftEther_VPN",
                "nat_traversal_version" to 1)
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

    private fun nowMillis() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
}
