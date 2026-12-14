package org.softether.android.directory

import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal object TcpRelayProbe {
    private const val TIMEOUT_MS = 4000

    // Public relays use self-signed certificates. This factory is confined to the
    // anonymous greeting. Only a user-initiated tunnel may store a certificate.
    private val factory by lazy {
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                throw CertificateException("Client certificates are unsupported")
            }
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val leaf = chain.firstOrNull() ?: throw CertificateException("Missing server certificate")
                leaf.checkValidity()
            }
        }
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
    }

    suspend fun measure(relay: Relay, fingerprint: String?): Long? = withContext(Dispatchers.IO) {
        val port = relay.tcp ?: return@withContext null
        val ip = InetAddress.getByAddress(relay.ip.split('.').map { it.toInt().toByte() }.toByteArray())
        withTimeoutOrNull(TIMEOUT_MS.toLong()) {
            suspendCancellableCoroutine { continuation ->
                val socket = Socket()
                continuation.invokeOnCancellation { runCatching { socket.close() } }
                val elapsed = try {
                    socket.use { exchange(it, ip, port, fingerprint) }
                } catch (_: IOException) {
                    null
                }
                continuation.resume(elapsed)
            }
        }
    }

    private fun exchange(socket: Socket, ip: InetAddress, port: Int, fingerprint: String?): Long? {
        val start = System.nanoTime()
        socket.connect(InetSocketAddress(ip, port), TIMEOUT_MS)
        socket.soTimeout = TIMEOUT_MS
        (factory.createSocket(socket, ip.hostAddress, port, true) as SSLSocket).use { tls ->
            tls.soTimeout = TIMEOUT_MS
            tls.startHandshake()
            if (fingerprint != null) {
                val cert = tls.session.peerCertificates.first().encoded
                val actual = MessageDigest.getInstance("SHA-1").digest(cert).joinToString(":") { "%02X".format(it) }
                if (actual != fingerprint) return null
            }
            val request = "POST /vpnsvc/connect.cgi HTTP/1.1\r\nHost: ${ip.hostAddress}\r\n" +
                "Content-Type: image/jpeg\r\nConnection: Keep-Alive\r\nContent-Length: 10\r\n\r\nVPNCONNECT"
            tls.outputStream.write(request.toByteArray(Charsets.US_ASCII))
            if (!hasHello(DataInputStream(tls.inputStream.buffered()))) return null
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start).coerceAtLeast(1)
        }
    }

    internal fun hasHello(input: DataInputStream): Boolean {
        val header = StringBuilder()
        while (!header.endsWith("\r\n\r\n")) {
            if (header.length >= 8192) return false
            header.append(input.readUnsignedByte().toChar())
        }
        val lines = header.toString().split("\r\n")
        if (lines.first().split(' ').getOrNull(1) != "200") return false
        val length = lines.singleOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: return false
        if (length !in 1..16384) return false
        val body = ByteArray(length).also(input::readFully)
        val fields = try {
            readPackFields(body, setOf("hello", "version", "build", "random"))
        } catch (_: IllegalArgumentException) {
            return false
        }
        return fields["hello"]?.singleOrNull()?.isNotEmpty() == true &&
            fields["version"]?.singleOrNull()?.size == 4 && fields["build"]?.singleOrNull()?.size == 4 &&
            fields["random"]?.singleOrNull()?.size == 20
    }
}
