package org.softether.android

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.Network
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.softether.android.directory.Relay

internal enum class Transport { TCP, UDP }

internal enum class TunnelPhase(val title: String) {
    CONNECTING("Connecting"),
    CONNECTED("Connected"),
    WAITING_FOR_NETWORK("Waiting for network"),
    RECONNECTING("Reconnecting"),
    DISCONNECTING("Disconnecting"),
}

internal data class TunnelState(
    val server: String = "",
    val transport: Transport? = null,
    val phase: TunnelPhase = TunnelPhase.CONNECTING,
    val error: String? = null,
) {
    val active get() = transport != null
}

class VpnEngine : VpnService() {
    companion object {
        private const val CONNECT = "connect"
        private const val STOP = "stop"
        private const val MAX_RETRIES = 5
        private const val STABLE_CONNECTION_MS = 60_000L
        private val mutableState = MutableStateFlow(TunnelState())
        internal val state = mutableState.asStateFlow()

        internal fun connectIntent(context: Context, relay: Relay, transport: Transport) =
            Intent(context, VpnEngine::class.java).setAction(CONNECT)
                .putExtra("ip", relay.ip)
                .putExtra("name", relay.host.ifBlank { relay.ip })
                .putExtra("tcp", relay.tcp ?: 0)
                .putExtra("udp", relay.udpPort ?: 0)
                .putExtra("transport", transport.name)

        internal fun stopIntent(context: Context) = Intent(context, VpnEngine::class.java).setAction(STOP)
    }

    @Volatile private var stopped = false
    private var revoked = false
    private var worker: Thread? = null
    // Network changes and stop requests wake the worker even when it is waiting offline.
    private val wakeups = ArrayBlockingQueue<Unit>(1)
    private val notifications get() = getSystemService(NotificationManager::class.java)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            CONNECT -> if (worker == null) {
                val ip = intent.getStringExtra("ip")
                val name = intent.getStringExtra("name")
                val transport = intent.getStringExtra("transport")?.let(Transport::valueOf)
                if (ip == null || name == null || transport == null) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                stopped = false
                revoked = false
                val label = "$name · ${transport.name}"
                mutableState.value = TunnelState(name, transport)
                VpnNotifier.createChannel(this)
                startForeground(VpnNotifier.ID, VpnNotifier.build(this, label, TunnelPhase.CONNECTING))
                val tcp = intent.getIntExtra("tcp", 0)
                val udp = intent.getIntExtra("udp", 0)
                worker = Thread({ runSession(ip, label, transport, tcp, udp) }, "SoftEther VPN").also { it.start() }
            }
            STOP -> requestStop()
            else -> if (worker == null) stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun requestStop() {
        stopped = true
        wakeups.offer(Unit)
        if (worker != null) {
            mutableState.value = mutableState.value.copy(phase = TunnelPhase.DISCONNECTING)
        } else {
            stopSelf()
        }
    }

    override fun onRevoke() {
        mainExecutor.execute {
            revoked = true
            requestStop()
        }
    }

    override fun onDestroy() {
        stopped = true
        wakeups.offer(Unit)
        super.onDestroy()
    }

    private fun runSession(ip: String, label: String, transport: Transport, tcp: Int, udp: Int) {
        var tunnel: ParcelFileDescriptor? = null
        var failureMessage: String? = null
        val networks = getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { wakeups.offer(Unit) }
            override fun onLost(network: Network) { wakeups.offer(Unit) }
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) { wakeups.offer(Unit) }
        }
        var registered = false
        try {
            networks.registerDefaultNetworkCallback(callback)
            registered = true
            SeNative.prepareAndInit(this)
            val config = configuration(ip, transport, tcp, udp)
            var retries = 0
            var retryAt = 0L
            while (!stopped) {
                val network = awaitNetwork(networks, label, retryAt) ?: return
                if (stopped) return
                publishPhase(label, if (retries > 0) TunnelPhase.RECONNECTING else TunnelPhase.CONNECTING)
                var connectedAt: Long? = null
                try {
                    val handle = SeNative.nativeConnect(config, false)
                    check(handle != 0L) { "Could not start the SoftEther session." }
                    try {
                        if (!awaitConfiguration(networks, network, handle)) return
                        verifyRelay(ip, handle)
                        if (stopped) return
                        checkNetwork(networks, network)
                        val replacement = createTunnel(label, handle)
                        val previous = tunnel
                        tunnel = replacement
                        previous?.close()
                        if (stopped) return
                        SeNative.nativeSetTunFd(handle, replacement.fd)
                        connectedAt = SystemClock.elapsedRealtime()
                        publishPhase(label, TunnelPhase.CONNECTED)
                        monitorConnection(networks, network, handle)
                    } finally {
                        SeNative.nativeDisconnect(handle)
                    }
                } catch (failure: ConnectionInterrupted) {
                    if (stopped) return
                    if (tunnel == null && retries == 0 && !failure.networkChanged) throw failure
                    if (connectedAt != null &&
                        SystemClock.elapsedRealtime() - connectedAt >= STABLE_CONNECTION_MS
                    ) {
                        retries = 0
                    }
                    if (retries == MAX_RETRIES) throw failure
                    retryAt = SystemClock.elapsedRealtime() + (1_000L shl retries)
                    retries++
                }
            }
        } catch (failure: Exception) {
            if (!stopped) failureMessage = failure.message ?: "VPN connection failed."
            Log.d("GateTunnel", "Session ended with ${failure.javaClass.simpleName}")
        } finally {
            try {
                // Keep the old interface routed until a replacement is ready or the session ends.
                tunnel?.close()
            } finally {
                try {
                    if (registered) networks.unregisterNetworkCallback(callback)
                } finally {
                    mainExecutor.execute {
                        worker = null
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        mutableState.value = TunnelState(
                            error = if (revoked) "VPN permission was revoked." else failureMessage,
                        )
                    }
                }
            }
        }
    }

    private fun publishPhase(label: String, phase: TunnelPhase) {
        mainExecutor.execute {
            if (!stopped && mutableState.value.phase != phase) {
                mutableState.value = mutableState.value.copy(phase = phase)
                notifications.notify(VpnNotifier.ID, VpnNotifier.build(this, label, phase))
            }
        }
    }

    private fun awaitNetwork(networks: ConnectivityManager, label: String, retryAt: Long): Network? {
        while (!stopped) {
            val network = networks.activeNetwork
            if (network == null) {
                publishPhase(label, TunnelPhase.WAITING_FOR_NETWORK)
                wakeups.take()
            } else {
                val remaining = retryAt - SystemClock.elapsedRealtime()
                if (remaining <= 0) return network
                publishPhase(label, TunnelPhase.RECONNECTING)
                wakeups.poll(remaining, TimeUnit.MILLISECONDS)
            }
        }
        return null
    }

    private fun awaitConfiguration(networks: ConnectivityManager, network: Network, handle: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 40_000L
        while (!stopped) {
            checkNetwork(networks, network)
            if (connectionStatus(handle, "Relay connection failed.") == SeNative.STATUS_CONFIG_OK) return true
            if (SystemClock.elapsedRealtime() >= deadline) throw ConnectionInterrupted("Relay connection timed out.")
            wakeups.poll(200, TimeUnit.MILLISECONDS)
        }
        return false
    }

    private fun monitorConnection(networks: ConnectivityManager, network: Network, handle: Long) {
        while (!stopped) {
            checkNetwork(networks, network)
            connectionStatus(handle, "The relay disconnected.")
            wakeups.poll(1, TimeUnit.SECONDS)
        }
    }

    private fun checkNetwork(networks: ConnectivityManager, expected: Network) {
        if (networks.activeNetwork != expected) {
            throw ConnectionInterrupted("The network changed.", networkChanged = true)
        }
    }

    private fun connectionStatus(handle: Long, fallback: String): Int {
        val current = SeNative.nativeGetStatus(handle)
        if (current == SeNative.STATUS_DISCONNECTED || current == SeNative.STATUS_CONFIG_ERROR) {
            throw ConnectionInterrupted(status(handle, fallback))
        }
        return current
    }

    private class ConnectionInterrupted(message: String, val networkChanged: Boolean = false) : Exception(message)

    private fun createTunnel(label: String, handle: Long): ParcelFileDescriptor {
        val info = SeNative.nativeGetIPv4Info(handle)
        check(info != null && info.size >= 5 && info[0].isNotBlank()) { "The relay did not provide an IPv4 address." }
        val dns = info.slice(3..4).filter { it.isNotBlank() && it != "0.0.0.0" }.distinct()
        check(dns.isNotEmpty()) { "The relay did not provide a DNS server." }
        val mask = InetAddresses.parseNumericAddress(info[1]).address
        val prefix = mask.sumOf { Integer.bitCount(it.toInt() and 255) }
        return Builder()
            .setSession(label)
            .setBlocking(true)
            .setMtu(1500)
            // The upstream native library owns its sockets. Exclude this UID
            // so its tunnel and directory sockets keep using the underlying network.
            .addDisallowedApplication(packageName)
            .addAddress(info[0], prefix)
            .addRoute("0.0.0.0", 0)
            .apply { dns.forEach { addDnsServer(it) } }
            .establish() ?: error("Android could not create the VPN interface.")
    }

    private fun status(handle: Long, fallback: String): String {
        val message = SeNative.nativeGetStatusText(handle)
        if (message.startsWith("No DHCP server responded", ignoreCase = true)) {
            return "The relay did not assign an IP address. Try another relay or transport."
        }
        // The English SoftEther error catalog appends the native error code.
        if (message.trimEnd().endsWith("(13)")) {
            return "The relay stopped responding. Select it to retry, or choose another relay."
        }
        return message.ifBlank { fallback }
    }

    private fun verifyRelay(ip: String, handle: Long) {
        val fingerprint = SeNative.nativeGetConnInfo(handle)?.getOrNull(6)
        check(fingerprint != null && Regex("(?:[0-9A-F]{2}:){19}[0-9A-F]{2}").matches(fingerprint)) {
            "The relay did not present a server certificate."
        }
        val known = getSharedPreferences("relay-certificates", MODE_PRIVATE)
        val saved = known.getString(ip, null)
        check(saved == null || saved == fingerprint) { "The relay certificate changed. Select another relay." }
        if (saved == null) {
            check(!stopped && known.edit().putString(ip, fingerprint).commit()) {
                "Could not remember the relay certificate."
            }
        }
    }

    private fun configuration(ip: String, transport: Transport, tcp: Int, udp: Int): String {
        val account = "AccountDatabase/Account0"
        val triples = requireNotNull(SeNative.nativeCfgParse(SeNative.nativeCfgDefault("VPN Gate")))
            .asList().chunked(3).associateBy { it[0] }.toMutableMap()
        fun set(path: String, type: String, value: Any) {
            val key = "$account/$path"
            triples[key] = listOf(key, type, value.toString())
        }
        val suffix = when {
            transport == Transport.TCP -> "/tcp"
            udp == 0 -> "/udp" // Upstream forces R-UDP via NAT traversal for a non-TCP hint.
            else -> ""
        }
        set("ClientOption/Hostname", "string", ip + suffix)
        set("ClientOption/Port", "uint", if (tcp > 0) tcp else 443)
        set("ClientOption/PortUDP", "uint", if (transport == Transport.UDP) udp else 0)
        set("ClientOption/HubName", "string", "VPNGATE")
        // The first TCP socket is bidirectional so DHCP can complete immediately.
        // A second socket lets the same session continue if one socket drops.
        set("ClientOption/HalfConnection", "bool", false)
        set("ClientOption/MaxConnection", "uint", if (transport == Transport.TCP) 2 else 1)
        set("ClientOption/DisableQoS", "bool", true)
        set("ClientOption/NoUdpAcceleration", "bool", true)
        set("ClientAuth/Username", "string", "vpn")
        set("ClientAuth/AuthType", "uint", 1)
        set("ClientAuth/HashedPassword", "byte", SeNative.nativeHashPassword("vpn", "vpn"))
        return SeNative.nativeCfgCompose(triples.values.flatten().toTypedArray())
    }
}
