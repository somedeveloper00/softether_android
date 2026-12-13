package org.softether.android

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketTimeoutException

internal interface UdpTransport {
    fun send(packet: DatagramPacket)
    fun receive(packet: DatagramPacket, timeoutMs: Int): Boolean
}

internal class DatagramTransport(private val socket: DatagramSocket) : UdpTransport {
    override fun send(packet: DatagramPacket) = socket.send(packet)

    override fun receive(packet: DatagramPacket, timeoutMs: Int): Boolean {
        socket.soTimeout = timeoutMs
        packet.length = packet.data.size
        return try {
            socket.receive(packet)
            true
        } catch (_: SocketTimeoutException) {
            false
        }
    }
}
