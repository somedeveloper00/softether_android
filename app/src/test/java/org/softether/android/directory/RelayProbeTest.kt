package org.softether.android.directory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest

class RelayProbeTest {
    @Test fun measuresEachTransportIndependently() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 1, loopback).use { tcp ->
            DatagramSocket(0, loopback).use { udp ->
                udp.soTimeout = 3_000
                val responder = async(Dispatchers.IO) {
                    val request = DatagramPacket(ByteArray(39), 39)
                    udp.receive(request)
                    val sha1 = MessageDigest.getInstance("SHA-1")
                    val key = sha1.digest(request.data.copyOf(20) + byteArrayOf(0, 0, 0, 8) +
                        "zurukko".encodeToByteArray())
                    val segment = ByteArray(80)
                    key.copyInto(segment)
                    sha1.digest(segment).copyInto(segment)
                    udp.send(DatagramPacket(segment, segment.size, request.socketAddress))
                }
                val result = RelayProbe.measure(localRelay(tcp.localPort, udp.localPort))
                responder.await()
                assertNotNull(result.tcp)
                assertNotNull(result.udp)
            }
        }
    }

    @Test fun doesNotTreatAnUnrelatedDatagramAsUdpLatency() = runBlocking {
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { udp ->
            udp.soTimeout = 3_000
            val responder = async(Dispatchers.IO) {
                val request = DatagramPacket(ByteArray(39), 39)
                udp.receive(request)
                val unrelated = ByteArray(80)
                udp.send(DatagramPacket(unrelated, unrelated.size, request.socketAddress))
            }
            val result = RelayProbe.measure(localRelay(tcp = null, udp = udp.localPort))
            responder.await()
            assertNull(result.udp)
        }
    }

    private fun localRelay(tcp: Int?, udp: Int) = Relay(
        ip = "127.0.0.1", host = "", country = "", score = null, ping = null,
        speed = null, sessions = null, logging = "", tcp = tcp, udp = true, udpPort = udp,
    )
}
