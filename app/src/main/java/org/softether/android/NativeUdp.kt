package org.softether.android

import android.net.Network
import android.net.VpnService
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress

internal class NativeUdp private constructor(private val socket: ParcelFileDescriptor) : UdpTransport, Closeable {
    override fun send(packet: DatagramPacket) {
        sendPacket(socket.fd, packet.data, packet.offset, packet.length, packet.address.address, packet.port)
    }

    override fun receive(packet: DatagramPacket, timeoutMs: Int): Boolean {
        require(packet.offset == 0)
        val result = receivePacket(socket.fd, packet.data, timeoutMs)
        if (result == 0L) return false
        val ip = (result ushr 32).toInt()
        if (ip != lastIp || lastAddress == null) {
            lastIp = ip
            lastAddress = InetAddress.getByAddress(ByteArray(4) { (ip ushr (24 - 8 * it)).toByte() })
        }
        packet.address = lastAddress
        packet.port = (result ushr 16).toInt() and 0xffff
        packet.length = result.toInt() and 0xffff
        return true
    }

    // Only the receive thread accesses this cache.
    private var lastIp = 0
    private var lastAddress: InetAddress? = null

    override fun close() = socket.close()

    companion object {
        init { System.loadLibrary("gateudp") }

        fun open(service: VpnService, network: Network): NativeUdp {
            val socket = ParcelFileDescriptor.adoptFd(openSocket())
            try {
                if (!service.protect(socket.fd)) throw IOException("UDP socket protection failed")
                network.bindSocket(socket.fileDescriptor)
                bindSocket(socket.fd)
                return NativeUdp(socket)
            } catch (failure: Throwable) {
                socket.close()
                throw failure
            }
        }

        @JvmStatic private external fun openSocket(): Int
        @JvmStatic private external fun bindSocket(fd: Int)
        @JvmStatic private external fun sendPacket(fd: Int, data: ByteArray, offset: Int, size: Int, ip: ByteArray, port: Int)
        @JvmStatic private external fun receivePacket(fd: Int, data: ByteArray, timeout: Int): Long
    }
}
