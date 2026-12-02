package org.softether.android

import android.net.ConnectivityManager
import android.net.InetAddresses
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Proxy
import java.net.URL
import kotlinx.coroutines.delay

internal suspend fun fetchPublicIp(networks: ConnectivityManager, tunnelAddress: String): String? {
    // Android can publish the new VPN Network after Builder.establish() returns.
    repeat(10) {
        val network = networks.findVpnNetwork()
        val addresses = network?.let { networks.getLinkProperties(it)?.linkAddresses }
        if (network != null && addresses?.any { it.address.hostAddress == tunnelAddress } == true) {
            return try {
                val connection = network.openConnection(URL("https://api.ipify.org"), Proxy.NO_PROXY)
                    as HttpURLConnection
                try {
                    connection.connectTimeout = 5_000
                    connection.readTimeout = 5_000
                    connection.instanceFollowRedirects = false
                    if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
                    val body = connection.inputStream.bufferedReader().use { reader ->
                        buildString {
                            repeat(32) {
                                val character = reader.read()
                                if (character == -1) return@buildString
                                append(character.toChar())
                            }
                        }
                    }
                    val address = body.trim()
                    if (body.length < 32 && InetAddresses.isNumericAddress(address) &&
                        InetAddresses.parseNumericAddress(address) is Inet4Address
                    ) address else null
                } finally {
                    connection.disconnect()
                }
            } catch (_: IOException) {
                null
            }
        }
        delay(200)
    }
    return null
}
