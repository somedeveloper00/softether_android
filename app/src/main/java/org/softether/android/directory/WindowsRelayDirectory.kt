package org.softether.android.directory

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

internal object WindowsRelayDirectory {
    private const val limit = 4 * 1024 * 1024
    // SubjectPublicKeyInfo of the vpngate_api_cert used by the Windows 9807 plugin.
    private const val publicKey = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDSryXXVwDu1yLfmVwb8x9dEf55" +
        "RVfUURu51tCoHuvxVVZX4GLp4pxv7PUReq5aFoeL+7KLaRlChSe4w++jQM5Hpr7D" +
        "aXEH5HXcWQ/zb+pN2aFitWdlpu+1JIQYiN+PxM/biz4Iia3NdIcJHosaTtleXsIt" +
        "Eb1hGsqu/cRktYy6ZwIDAQAB"

    fun udpPort(ip: String, name: String, rows: List<Relay> = fetch()): Int? {
        val candidates = rows.filter { it.ip == ip }
        val host = name.trimEnd('.')
        val match = candidates.singleOrNull { it.host.trimEnd('.').equals(host, ignoreCase = true) }
            ?: candidates.singleOrNull()?.takeIf { host.isBlank() || host == ip || it.host.isBlank() }
        return match?.udpPort
    }

    fun fetch(): List<Relay> {
        val shard = Random.nextInt(256).toString(16).padStart(2, '0')
        val url = URL("http://x${shard[0]}.x${shard[1]}.client.api.vpngate2.jp/api/")
        val connection = url.openConnection() as HttpURLConnection
        return try {
            connection.useCaches = false
            connection.connectTimeout = 3500
            connection.readTimeout = 3500
            connection.instanceFollowRedirects = false
            if (connection.responseCode != 200) return emptyList()
            val data = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    if (out.size() + size > limit) return emptyList()
                    out.write(buffer, 0, size)
                }
                out.toByteArray()
            }
            decode(data)
        } catch (_: IOException) {
            emptyList()
        } finally {
            connection.disconnect()
        }
    }

    fun decode(file: ByteArray): List<Relay> {
        return try {
            require(file.size in 261..limit)
            require(String(file, 0, 19, Charsets.US_ASCII) == "[VPNGate Data File]")
            val key = MessageDigest.getInstance("SHA-1").digest(file.copyOfRange(240, 260))
            val cipher = Cipher.getInstance("RC4")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "RC4"))
            val envelope = fields(cipher.doFinal(file, 260, file.size - 260),
                setOf("data", "timestamp", "sign", "data_size", "compressed"))
            fun single(name: String) = requireNotNull(envelope[name]?.singleOrNull())
            val data = single("data")
            val sizeBytes = single("data_size")
            val size = integer(sizeBytes)
            require(size in 1..limit)
            val signingKey = KeyFactory.getInstance("RSA").generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(publicKey)))
            val signature = Signature.getInstance("SHA1withRSA")
            signature.initVerify(signingKey)
            signature.update(single("timestamp").also { require(it.size == 8) })
            signature.update(data)
            signature.update(sizeBytes)
            require(signature.verify(single("sign")))
            val body = if (integer(single("compressed")) == 0) data else {
                InflaterInputStream(data.inputStream()).use { input ->
                    ByteArray(size).also {
                        java.io.DataInputStream(input).readFully(it)
                        require(input.read() == -1)
                    }
                }
            }
            require(body.size == size)
            relays(body)
        } catch (_: IllegalArgumentException) {
            emptyList()
        } catch (_: GeneralSecurityException) {
            emptyList()
        } catch (_: IOException) {
            emptyList()
        }
    }

    private fun relays(data: ByteArray): List<Relay> {
        val rows = fields(data, setOf("NumHosts", "IP", "Fqdn", "UdpPort", "CountryFull", "CountryShort",
            "SslPorts", "NumClients", "Score", "SpeedToJapan", "PingToJapan"))
        val count = integer(requireNotNull(rows["NumHosts"]?.singleOrNull()))
        require(count in 1..4096)
        fun value(name: String, index: Int) = rows[name]?.getOrNull(index)
        fun text(name: String, index: Int) = value(name, index)?.decodeToString().orEmpty()
        fun long(name: String, index: Int) = value(name, index)?.takeIf { it.size == 8 }?.let { ByteBuffer.wrap(it).long }
        return (0 until count).mapNotNull { index ->
            val ip = text("IP", index)
            val udp = value("UdpPort", index)?.let(::integer)?.takeIf { it in 1..65535 }
            if (!GateFeed.publicIpv4(ip) || udp == null) return@mapNotNull null
            val tcp = text("SslPorts", index).split(',', ' ').firstNotNullOfOrNull {
                it.toIntOrNull()?.takeIf { port -> port in 1..65535 }
            }
            Relay(ip, text("Fqdn", index), text("CountryFull", index), long("Score", index),
                value("PingToJapan", index)?.let(::integer), long("SpeedToJapan", index),
                value("NumClients", index)?.let(::integer), "", tcp, true, udp, text("CountryShort", index))
        }
    }

    private fun integer(bytes: ByteArray): Int {
        require(bytes.size == 4)
        return ByteBuffer.wrap(bytes).int
    }

    // SoftEther PACK stores a column as a type and a sequence of length-prefixed or fixed-width values.
    private fun fields(bytes: ByteArray, wanted: Set<String>): Map<String, List<ByteArray>> {
        val input = ByteBuffer.wrap(bytes)
        fun nextInt(): Int {
            require(input.remaining() >= 4)
            return input.int
        }
        fun take(size: Int): ByteArray {
            require(size in 0..input.remaining())
            return ByteArray(size).also(input::get)
        }
        return buildMap {
            repeat(nextInt().also { require(it in 1..256) }) {
                val name = take(nextInt().also { require(it in 2..256) } - 1).decodeToString()
                val type = nextInt()
                val count = nextInt()
                require(count in 1..4096)
                val values = if (name in wanted) ArrayList<ByteArray>(count) else null
                repeat(count) {
                    val length = when (type) {
                        0 -> 4
                        4 -> 8
                        1, 2, 3 -> nextInt()
                        else -> throw IllegalArgumentException("Unknown PACK value type")
                    }
                    require(length in 0..input.remaining())
                    if (values == null) input.position(input.position() + length) else values.add(take(length))
                }
                if (values != null) require(put(name, values) == null)
            }
            require(!input.hasRemaining())
        }
    }
}
