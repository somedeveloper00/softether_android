package org.softether.android

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process

@Suppress("DEPRECATION")
internal fun ConnectivityManager.findVpnNetwork(): Network? {
    fun isTunnel(network: Network): Boolean {
        val capabilities = getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (Build.VERSION.SDK_INT < 30 || capabilities.ownerUid == Process.myUid())
    }

    // The SoftEther sockets bind the process to the underlying network.
    return activeNetwork?.takeIf(::isTunnel) ?: allNetworks.firstOrNull(::isTunnel)
}
