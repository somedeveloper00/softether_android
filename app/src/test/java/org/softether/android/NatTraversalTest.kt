package org.softether.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.nio.channels.DatagramChannel
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class NatTraversalTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val operation = "nat_t_connect_request"

    @Test fun resolvesAlternateRegistryWhenPrimaryDnsFails() {
        val primary = "x0.x0.dev.servers.nat-traversal.softether-network.net."
        val alternate = "x0.x0.dev.servers.nat-traversal.uxcom.jp."
        val lookups = mutableListOf<String>()
        val endpoint = NatTraversal.resolveRegistry(primary) { hostname ->
            lookups += hostname
            if (hostname == primary) throw UnknownHostException(hostname)
            arrayOf(loopback)
        }
        assertEquals(listOf(primary, alternate), lookups)
        assertEquals(InetSocketAddress(loopback, 5004), endpoint)
    }

    @Test fun retriesAndAnswersChallengeOnTheSocketUsedByTheTunnel() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            localSocket().use { registry ->
                localSocket().use { relay ->
                    DatagramChannel.open().use { channel ->
                        channel.bind(InetSocketAddress(loopback, 0))
                        val task = executor.submit {
                            val first = registry.packet()
                            val original = requestFields(first)
                            assertFalse("hint" in original)
                            val retry = registry.packet()
                            assertEquals(first.socketAddress, retry.socketAddress)
                            assertEquals(original, requestFields(retry))

                            val cookie = 1234L
                            registry.reply(retry, mapOf("cookie" to cookie))
                            val response = registry.packet()
                            val fields = requestFields(response)
                            assertEquals(original["tran_id"], fields["tran_id"])
                            assertEquals(cookie, fields["cookie"])
                            assertEquals(first.socketAddress, response.socketAddress)
                            val endpoint = mapOf("result_ip" to loopback.hostAddress, "result_port" to relay.localPort)
                            registry.reply(response, endpoint + mapOf("tran_id" to 0L, "opcode" to operation, "ok" to 1))
                            localSocket().use { punchedPort ->
                                punchedPort.send(DatagramPacket(byteArrayOf(1), 1, response.socketAddress))
                                registry.reply(response, endpoint + mapOf(
                                    "tran_id" to requireNotNull(fields["tran_id"]), "opcode" to operation, "ok" to 1,
                                ))

                                val hello = punchedPort.packet()
                                assertEquals(first.socketAddress, hello.socketAddress)
                                assertTrue(hello.length in RudpHandshake.MIN_HELLO_SIZE..RudpHandshake.MAX_WINDOWS_HELLO_SIZE)
                                // A packet from the advertised peer still needs a valid first signature.
                                punchedPort.send(DatagramPacket(ByteArray(80), 80, hello.socketAddress))
                                val key = RudpHandshake.replyKey(hello.data.copyOf(RudpHandshake.NONCE_SIZE))
                                val segment = ByteArray(80)
                                key.copyInto(segment)
                                MessageDigest.getInstance("SHA-1").digest(segment).copyInto(segment)
                                localSocket().use { mappedPort ->
                                    mappedPort.send(DatagramPacket(segment, segment.size, hello.socketAddress))
                                    val followUp = mappedPort.packet()
                                    assertEquals(first.socketAddress, followUp.socketAddress)
                                    assertArrayEquals(byteArrayOf(1, 2, 3), followUp.data.copyOf(followUp.length))
                                }
                            }
                        }
                        val endpoint = NatTraversal.discover(channel.socket(), loopback, 3_000) {
                            InetSocketAddress(loopback, registry.localPort)
                        }
                        NatUdpBridge(DatagramTransport(channel.socket()), endpoint).use { bridge ->
                            localSocket().use { client ->
                                val hello = ByteArray(RudpHandshake.HELLO_SIZE)
                                client.send(DatagramPacket(hello, hello.size, loopback, bridge.localPort))
                                val reply = client.packet()
                                assertEquals(bridge.localPort, reply.port)
                                val key = RudpHandshake.replyKey(hello.copyOf(RudpHandshake.NONCE_SIZE))
                                assertTrue(RudpHandshake.matchesReply(reply.data.copyOf(reply.length), key))
                                val followUp = byteArrayOf(1, 2, 3)
                                client.send(DatagramPacket(followUp, followUp.size, loopback, bridge.localPort))
                                task.get(3, TimeUnit.SECONDS)
                            }
                        }
                    }
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun acceptsAlternateRegistryEndpoint() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            localSocket().use { registry ->
                localSocket().use { client ->
                    val task = executor.submit {
                        val request = registry.packet()
                        registry.reply(request, mapOf(
                            "opcode" to operation, "tran_id" to requireNotNull(requestFields(request)["tran_id"]),
                            "ok" to 1, "result_ip" to "192.0.2.8", "result_port" to 4567,
                        ))
                    }
                    val endpoint = NatTraversal.discover(client, loopback, 3_000) {
                        InetSocketAddress(loopback, registry.localPort)
                    }
                    assertEquals(InetSocketAddress("192.0.2.8", 4567), endpoint)
                    task.get(3, TimeUnit.SECONDS)
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun usesFreshAdvertisedEndpointForSameLanResult() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            localSocket().use { registry ->
                localSocket().use { client ->
                    localSocket().use { punchedPort ->
                        val task = executor.submit {
                            val request = registry.packet()
                            punchedPort.send(DatagramPacket(byteArrayOf(1), 1, request.socketAddress))
                            registry.reply(request, mapOf(
                                "opcode" to operation, "tran_id" to requireNotNull(requestFields(request)["tran_id"]),
                                "ok" to 1, "result_ip" to loopback.hostAddress, "result_port" to 4567,
                                "same_lan" to 1,
                            ))
                        }
                        val endpoint = NatTraversal.discoverEndpoint(client, loopback, 3_000) {
                            InetSocketAddress(loopback, registry.localPort)
                        }
                        assertTrue(endpoint.sameLan)
                        assertEquals(InetSocketAddress(loopback, 4567), endpoint.address)
                        task.get(3, TimeUnit.SECONDS)
                    }
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun distinguishesRegistryRejectionFromTimeout() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            localSocket().use { registry ->
                localSocket().use { client ->
                    val task = executor.submit {
                        repeat(2) {
                            val request = registry.packet()
                            registry.reply(request, mapOf(
                                "opcode" to operation, "tran_id" to requireNotNull(requestFields(request)["tran_id"]),
                                "ok" to 0,
                            ))
                        }
                    }
                    val registries = mutableListOf<String>()
                    val error = assertThrows(NatTraversal.NoEndpoint::class.java) {
                        NatTraversal.discover(client, loopback, 3_000) {
                            registries += it
                            InetSocketAddress(loopback, registry.localPort)
                        }
                    }
                    assertEquals(2, registries.size)
                    assertFalse(".dev." in registries.first())
                    assertEquals(registries.first().replace(".servers.", ".dev.servers."), registries.last())
                    assertEquals("The SoftEther UDP registry has no endpoint for this relay.", error.message)
                    task.get(3, TimeUnit.SECONDS)
                    val timeout = assertThrows(NatTraversal.Failure::class.java) {
                        NatTraversal.discover(client, loopback, 350) {
                            InetSocketAddress(loopback, registry.localPort)
                        }
                    }
                    assertEquals("The SoftEther UDP registry did not respond in time.", timeout.message)
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun localSocket() = DatagramSocket(0, loopback).apply { soTimeout = 3_000 }

    private fun DatagramSocket.packet() = DatagramPacket(ByteArray(4096), 4096).also(::receive)

    private fun requestFields(packet: DatagramPacket): Map<String, Any> =
        DataInputStream(ByteArrayInputStream(packet.data, 0, packet.length)).use { input ->
            buildMap {
                repeat(input.readInt()) {
                    val name = input.readNBytes(input.readInt() - 1).decodeToString()
                    val type = input.readInt()
                    assertEquals(1, input.readInt())
                    put(name, when (type) {
                        0 -> input.readInt()
                        2 -> input.readNBytes(input.readInt()).decodeToString()
                        4 -> input.readLong()
                        else -> error("Unexpected PACK type $type")
                    })
                }
            }
        }

    private fun DatagramSocket.reply(request: DatagramPacket, fields: Map<String, Any>) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeInt(fields.size)
            for ((name, value) in fields) {
                output.writeInt(name.length + 1)
                output.writeBytes(name)
                output.writeInt(when (value) { is Int -> 0; is Long -> 4; else -> 2 })
                output.writeInt(1)
                when (value) {
                    is Int -> output.writeInt(value)
                    is Long -> output.writeLong(value)
                    is String -> {
                        output.writeInt(value.length)
                        output.writeBytes(value)
                    }
                }
            }
        }
        val payload = bytes.toByteArray()
        send(DatagramPacket(payload, payload.size, request.socketAddress))
    }
}
