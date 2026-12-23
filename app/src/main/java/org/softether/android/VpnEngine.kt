package org.softether.android

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.softether.android.directory.Relay
import org.softether.android.directory.WindowsRelayDirectory

internal enum class Transport { TCP, UDP }

// SoftEther appends ERR_CONNECT_FAILED, ERR_DISCONNECTED or ERR_SESSION_TIMEOUT.
internal fun isTransientDialError(message: String): Boolean {
    val text = message.trimEnd()
    return !text.startsWith("No DHCP server responded", ignoreCase = true) &&
        (text.endsWith("(1)") || text.endsWith("(3)") || text.endsWith("(13)"))
}

internal enum class TunnelPhase(val title: String) {
    CONNECTING("Connecting"),
    CONNECTED("Connected"),
    WAITING_FOR_NETWORK("Waiting for network"),
    RECONNECTING("Reconnecting"),
    PAUSING("Pausing"),
    PAUSED("Paused"),
    DISCONNECTING("Disconnecting"),
}

internal data class TunnelState(
    val server: String = "",
    val transport: Transport? = null,
    val phase: TunnelPhase = TunnelPhase.CONNECTING,
    val error: String? = null,
    val attemptId: Long = 0L,
    val serverIp: String = "",
) {
    val active get() = transport != null
    val stopping get() = active && (phase == TunnelPhase.PAUSING || phase == TunnelPhase.DISCONNECTING)
}

class VpnEngine : VpnService() {
    companion object {
        private const val CONNECT = "connect"
        private const val CONNECT_IF_IDLE = "connect_if_idle"
        private const val STOP = "stop"
        private const val PAUSE = "pause"
        private const val RESUME = "resume"
        private const val KILL_SWITCH_STATUS = "kill_switch_status"
        private const val MAX_RETRIES = 5
        private const val STABLE_CONNECTION_MS = 60_000L
        private val mutableState = MutableStateFlow(TunnelState())
        internal val state = mutableState.asStateFlow()

        internal fun connectIntent(context: Context, relay: Relay, transport: Transport, attemptId: Long = 0L) =
            VpnConnection(relay, transport, attemptId).putExtras(Intent(context, VpnEngine::class.java).setAction(CONNECT))

        internal fun shortcutConnectIntent(context: Context, connection: VpnConnection) =
            connection.putExtras(Intent(context, VpnEngine::class.java).setAction(CONNECT_IF_IDLE))

        internal fun stopIntent(context: Context) = Intent(context, VpnEngine::class.java).setAction(STOP)

        internal fun pauseIntent(context: Context) = Intent(context, VpnEngine::class.java).setAction(PAUSE)

        internal fun resumeIntent(context: Context) = Intent(context, VpnEngine::class.java).setAction(RESUME)

        internal fun killSwitchStatusIntent(context: Context) =
            Intent(context, VpnEngine::class.java).setAction(KILL_SWITCH_STATUS)
    }

    internal inner class KillSwitchStatusBinder : Binder() {
        fun isEnabled(): Boolean = isLockdownEnabled
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == KILL_SWITCH_STATUS) KillSwitchStatusBinder() else super.onBind(intent)

    @Volatile private var stopped = false
    private var revoked = false
    private var destroyed = false
    private var worker: Thread? = null
    private var currentSession: VpnConnection? = null
    private var nextSession: VpnConnection? = null
    // Network changes and stop requests wake the worker even when it is waiting offline.
    private val wakeups = ArrayBlockingQueue<Unit>(1)
    private val notifications get() = getSystemService(NotificationManager::class.java)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ReleaseAnalysisGuard.check()
        when (intent?.action) {
            CONNECT, CONNECT_IF_IDLE -> {
                val session = VpnConnection.from(intent)
                if (session != null) {
                    if (worker == null && (currentSession == null || intent.action == CONNECT)) {
                        startSession(session)
                    } else if (intent.action == CONNECT) {
                        nextSession = session
                        requestStop()
                    }
                } else if (currentSession == null) {
                    stopSelf(startId)
                }
            }
            PAUSE -> if (worker != null && mutableState.value.phase == TunnelPhase.CONNECTED) {
                requestStop(TunnelPhase.PAUSING)
            } else if (currentSession == null) {
                stopSelf(startId)
            }
            RESUME -> if (mutableState.value.phase == TunnelPhase.PAUSED) {
                currentSession?.let(::startSession)
            } else if (currentSession == null) {
                stopSelf(startId)
            }
            STOP -> {
                nextSession = null
                requestStop()
            }
            else -> if (currentSession == null) stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startSession(session: VpnConnection) {
        stopped = false
        revoked = false
        currentSession = session
        val label = "${session.name} · ${session.transport.name}"
        VpnNotifier.createChannel(this)
        startForeground(VpnNotifier.ID, VpnNotifier.build(this, label, TunnelPhase.CONNECTING))
        if (session.attemptId == 0L) session.remember(this)
        publishState(TunnelState(session.name, session.transport, attemptId = session.attemptId, serverIp = session.ip))
        worker = Thread({
            runSession(session, label)
        }, "SoftEther VPN").also { it.start() }
    }

    private fun requestStop(phase: TunnelPhase = TunnelPhase.DISCONNECTING) {
        stopped = true
        wakeups.offer(Unit)
        if (worker != null) {
            updatePhase(phase)
        } else {
            val stoppedAttemptId = currentSession?.attemptId ?: 0L
            currentSession = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            publishState(TunnelState(
                error = if (revoked) "VPN permission was revoked." else null,
                attemptId = stoppedAttemptId,
            ))
            stopSelf()
        }
    }

    override fun onRevoke() {
        mainExecutor.execute {
            revoked = true
            nextSession = null
            requestStop()
        }
    }

    override fun onDestroy() {
        destroyed = true
        val destroyedAttemptId = currentSession?.attemptId ?: 0L
        currentSession = null
        nextSession = null
        stopped = true
        wakeups.offer(Unit)
        if (mutableState.value.active) publishState(TunnelState(attemptId = destroyedAttemptId))
        super.onDestroy()
    }

    private fun runSession(session: VpnConnection, label: String) {
        val ip = session.ip
        val transport = session.transport
        var tunnel: ParcelFileDescriptor? = null
        var failureMessage: String? = null
        val networks = getSystemService(ConnectivityManager::class.java)
        val previousBinding = networks.boundNetworkForProcess
        val underlying = AtomicReference<Network?>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                underlying.set(network)
                wakeups.offer(Unit)
            }

            override fun onLost(network: Network) {
                underlying.compareAndSet(network, null)
                wakeups.offer(Unit)
            }
        }
        var registered = false
        try {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            if (Build.VERSION.SDK_INT >= 31) {
                networks.registerBestMatchingNetworkCallback(request, callback, Handler(mainLooper))
            } else {
                networks.requestNetwork(request, callback)
            }
            registered = true
            SeNative.prepareAndInit(this)
            var retries = 0
            var retryAt = 0L
            while (!stopped) {
                val network = awaitNetwork(underlying, retryAt) ?: return
                if (stopped) return
                publishPhase(if (retries > 0) TunnelPhase.RECONNECTING else TunnelPhase.CONNECTING)
                var connectedAt: Long? = null
                try {
                    // The native core opens its own sockets. Keep those sockets and
                    // directory requests on the underlying network.
                    if (networks.boundNetworkForProcess != network && !networks.bindProcessToNetwork(network)) {
                        throw ConnectionInterrupted("The network changed.", networkChanged = true)
                    }
                    withDialEndpoint(session, network, underlying) { host, port, bridge ->
                        val config = configuration(host, transport, session.tcp, port)
                        val handle = SeNative.nativeConnect(config, false)
                        check(handle != 0L) { "Could not start the SoftEther session." }
                        try {
                            if (!awaitConfiguration(underlying, network, handle, transport, bridge)) return
                            verifyRelay(ip, handle)
                            if (stopped) return
                            checkNetwork(underlying, network)
                            val info = SeNative.nativeGetIPv4Info(handle)
                            check(info != null && info.size >= 5 && info[0].isNotBlank()) {
                                "The relay did not provide an IPv4 address."
                            }
                            val replacement = createTunnel(label, info, network, transport)
                            val previous = tunnel
                            tunnel = replacement
                            previous?.close()
                            if (stopped) return
                            SeNative.nativeSetTunFd(handle, replacement.fd)
                            connectedAt = SystemClock.elapsedRealtime()
                            publishPhase(TunnelPhase.CONNECTED)
                            val lookup = CoroutineScope(Dispatchers.IO).launch {
                                val address = fetchPublicIp(networks, info[0]) ?: return@launch
                                withContext(Dispatchers.Main) {
                                    if (!stopped && underlying.get() == network) {
                                        val message = AppLanguage.localized(this@VpnEngine)
                                            .getString(R.string.public_ip_address, address)
                                        Toast.makeText(this@VpnEngine, message, Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            try {
                                monitorConnection(underlying, network, handle, bridge)
                            } finally {
                                lookup.cancel()
                            }
                        } finally {
                            SeNative.nativeDisconnect(handle)
                        }
                    }
                } catch (failure: ConnectionInterrupted) {
                    if (stopped) return
                    if (tunnel == null && !failure.networkChanged &&
                        !(transport == Transport.TCP && retries == 0 && failure.dialFailed)
                    ) throw failure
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
            if (!stopped) Log.d("GateTunnel", "$transport session failed: $failureMessage", failure)
        } finally {
            try {
                // Keep the old interface routed until a replacement is ready or the session ends.
                tunnel?.close()
            } finally {
                try {
                    if (networks.boundNetworkForProcess != previousBinding &&
                        !networks.bindProcessToNetwork(previousBinding)
                    ) {
                        networks.bindProcessToNetwork(null)
                    }
                    if (registered) networks.unregisterNetworkCallback(callback)
                } finally {
                    mainExecutor.execute {
                        worker = null
                        if (!destroyed) {
                            val replacement = nextSession
                            nextSession = null
                            if (replacement != null && !revoked) {
                                startSession(replacement)
                            } else if (!revoked && mutableState.value.phase == TunnelPhase.PAUSING) {
                                updatePhase(TunnelPhase.PAUSED)
                            } else {
                                currentSession = null
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf()
                                publishState(TunnelState(
                                    error = if (revoked) "VPN permission was revoked." else failureMessage,
                                    attemptId = session.attemptId,
                                ))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun publishPhase(phase: TunnelPhase) {
        mainExecutor.execute {
            if (!stopped) updatePhase(phase)
        }
    }

    private fun updatePhase(phase: TunnelPhase) {
        val state = mutableState.value
        if (!state.active || state.phase == phase) return
        if (phase == TunnelPhase.CONNECTED) currentSession?.takeIf { it.attemptId != 0L }?.remember(this)
        publishState(state.copy(phase = phase))
        notifications.notify(VpnNotifier.ID, VpnNotifier.build(this, "${state.server} · ${state.transport}", phase))
    }

    private fun publishState(state: TunnelState) {
        if (mutableState.value == state) return
        mutableState.value = state
        VpnWidget.refresh(this)
    }

    private fun awaitNetwork(underlying: AtomicReference<Network?>, retryAt: Long): Network? {
        while (!stopped) {
            val network = underlying.get()
            if (network == null) {
                publishPhase(TunnelPhase.WAITING_FOR_NETWORK)
                wakeups.take()
            } else {
                val remaining = retryAt - SystemClock.elapsedRealtime()
                if (remaining <= 0) return network
                publishPhase(TunnelPhase.RECONNECTING)
                wakeups.poll(remaining, TimeUnit.MILLISECONDS)
            }
        }
        return null
    }

    private inline fun withDialEndpoint(
        session: VpnConnection, network: Network,
        underlying: AtomicReference<Network?>,
        connect: (String, Int, NatUdpBridge?) -> Unit,
    ) {
        val ip = session.ip
        if (session.transport == Transport.TCP) {
            connect(ip, 0, null)
            return
        }
        var directFailure: ConnectionInterrupted? = null
        if (session.udp > 0) {
            try {
                dialDirectUdp(ip, session.udp, network, connect)
                return
            } catch (failure: ConnectionInterrupted) {
                if (!failure.dialFailed) throw failure
                directFailure = failure
                checkNetwork(underlying, network)
                if (stopped) return
            }
        }
        var mappedPort: Int? = null
        val dialError = try {
            val sameLanEndpoint = NativeUdp.open(this, network).use { channel ->
                val discovered = NatTraversal.discoverEndpoint(
                    channel, InetAddresses.parseNumericAddress(ip), NatTraversal.CONNECT_TIMEOUT_MS,
                    checkActive = {
                        if (stopped) throw ConnectionInterrupted("The VPN connection was cancelled.")
                        checkNetwork(underlying, network)
                    },
                    resolve = { NatTraversal.resolveRegistry(it, network::getAllByName) },
                )
                val endpoint = discovered.address
                checkNetwork(underlying, network)
                if (stopped) return
                if (discovered.sameLan) {
                    endpoint
                } else {
                    if (endpoint.address.hostAddress == ip) mappedPort = endpoint.port
                    NatUdpBridge(channel, endpoint).use { connect(NatUdpBridge.LOOPBACK, it.localPort, it) }
                    null
                }
            }
            if (sameLanEndpoint != null) {
                // Match NewRUDPClientNatT: a same-LAN result starts a direct R-UDP
                // session on a new socket instead of retaining the registry mapping.
                dialDirectUdp(
                    requireNotNull(sameLanEndpoint.address.hostAddress), sameLanEndpoint.port, network, connect,
                )
            }
            return
        } catch (failure: ConnectionInterrupted) {
            if (!failure.dialFailed) throw failure
            failure
        } catch (failure: IOException) {
            checkNetwork(underlying, network)
            val message = if (failure is NatTraversal.Failure) failure.message.orEmpty()
                else "Android could not use the SoftEther UDP socket."
            if (failure !is NatTraversal.Failure || !failure.retryOtherRegistry) {
                throw ConnectionInterrupted(message, cause = failure)
            }
            directFailure ?: ConnectionInterrupted(message, cause = failure)
        }
        checkNetwork(underlying, network)
        if (stopped) return
        val port = session.freshUdpPort(mappedPort, WindowsRelayDirectory.fetch())
        checkNetwork(underlying, network)
        if (stopped) return
        dialDirectUdp(ip, port ?: throw dialError, network, connect)
    }

    private inline fun dialDirectUdp(
        ip: String, port: Int, network: Network,
        connect: (String, Int, NatUdpBridge?) -> Unit,
    ) {
        try {
            NativeUdp.open(this, network).use { socket ->
                val endpoint = InetSocketAddress(InetAddresses.parseNumericAddress(ip), port)
                NatUdpBridge(socket, endpoint).use { connect(NatUdpBridge.LOOPBACK, it.localPort, it) }
            }
        } catch (failure: IOException) {
            throw ConnectionInterrupted("Android could not use the SoftEther UDP socket.", cause = failure)
        }
    }

    private fun awaitConfiguration(
        underlying: AtomicReference<Network?>, network: Network, handle: Long,
        transport: Transport, bridge: NatUdpBridge?,
    ): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 40_000L
        val fallback = if (transport == Transport.UDP) "The relay did not establish a SoftEther UDP session."
            else "Relay connection failed."
        while (!stopped) {
            checkNetwork(underlying, network)
            checkUdpBridge(bridge)
            if (connectionStatus(handle, fallback, transport) == SeNative.STATUS_CONFIG_OK) return true
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw ConnectionInterrupted("Relay connection timed out.", dialFailed = true)
            }
            wakeups.poll(200, TimeUnit.MILLISECONDS)
        }
        return false
    }

    private fun monitorConnection(
        underlying: AtomicReference<Network?>, network: Network, handle: Long, bridge: NatUdpBridge?,
    ) {
        while (!stopped) {
            checkNetwork(underlying, network)
            checkUdpBridge(bridge)
            connectionStatus(handle, "The relay disconnected.")
            wakeups.poll(1, TimeUnit.SECONDS)
        }
    }

    private fun checkUdpBridge(bridge: NatUdpBridge?) {
        bridge?.failure?.let { throw ConnectionInterrupted("The SoftEther UDP socket stopped responding.", cause = it) }
    }

    private fun checkNetwork(underlying: AtomicReference<Network?>, expected: Network) {
        if (underlying.get() != expected) {
            throw ConnectionInterrupted("The network changed.", networkChanged = true)
        }
    }

    private fun connectionStatus(handle: Long, fallback: String, transport: Transport? = null): Int {
        val current = SeNative.nativeGetStatus(handle)
        if (current == SeNative.STATUS_DISCONNECTED || current == SeNative.STATUS_CONFIG_ERROR) {
            val message = SeNative.nativeGetStatusText(handle)
            val dialFailed = transport != null && isTransientDialError(message)
            throw ConnectionInterrupted(
                if (transport == Transport.UDP && dialFailed) fallback else status(message, fallback),
                dialFailed = dialFailed,
            )
        }
        return current
    }

    private class ConnectionInterrupted(
        message: String,
        val networkChanged: Boolean = false,
        val dialFailed: Boolean = false,
        cause: Throwable? = null,
    ) : Exception(message, cause)

    private fun createTunnel(
        label: String, info: Array<String>, network: Network, transport: Transport,
    ): ParcelFileDescriptor {
        val hasGateway = info[2].isNotBlank() && info[2] != "0.0.0.0"
        val hasDhcpDefault = info.getOrNull(5).orEmpty().split(';').any { route ->
            route.startsWith("0.0.0.0/0@") && route.substringAfter('@') !in listOf("", "0.0.0.0")
        }
        check(hasGateway || hasDhcpDefault) {
            "The relay did not provide an internet gateway. Choose another relay."
        }
        val dns = info.slice(3..4).filter { it.isNotBlank() && it != "0.0.0.0" }.distinct()
        check(dns.isNotEmpty()) { "The relay did not provide a DNS server." }
        val mask = InetAddresses.parseNumericAddress(info[1]).address
        val prefix = mask.sumOf { Integer.bitCount(it.toInt() and 255) }
        // Outer TCP can segment the VPN stream. R-UDP needs room for datagram overhead.
        val mtu = if (transport == Transport.TCP) {
            val linkMtu = getSystemService(ConnectivityManager::class.java).getLinkProperties(network)?.mtu
            (linkMtu?.takeIf { it > 0 } ?: 1500).coerceIn(1280, 1500)
        } else {
            1280
        }
        return Builder()
            .setSession(label)
            .setUnderlyingNetworks(arrayOf(network))
            .setBlocking(true)
            .setMtu(mtu)
            .addAddress(info[0], prefix)
            .addRoute("0.0.0.0", 0)
            .apply { dns.forEach { addDnsServer(it) } }
            .establish() ?: error("Android could not create the VPN interface.")
    }

    private fun status(message: String, fallback: String): String {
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
        val hostname = if (transport == Transport.TCP) "$ip/tcp" else ip
        set("ClientOption/Hostname", "string", hostname)
        set("ClientOption/Port", "uint", if (tcp > 0) tcp else 443)
        set("ClientOption/PortUDP", "uint", if (transport == Transport.UDP) udp else 0)
        set("ClientOption/HubName", "string", "VPNGATE")
        // Windows VPN Gate build 9807 uses one bidirectional stream for ordered packet delivery.
        set("ClientOption/HalfConnection", "bool", false)
        set("ClientOption/MaxConnection", "uint", 1)
        set("ClientOption/DisableQoS", "bool", true)
        // The native core sees loopback for UDP. Its separate acceleration socket needs a real relay.
        set("ClientOption/NoUdpAcceleration", "bool", true)
        set("ClientAuth/Username", "string", "vpn")
        if (transport == Transport.UDP) {
            // The VPN Gate plugin uses anonymous authentication for its public vpn account.
            set("ClientAuth/AuthType", "uint", 0)
        } else {
            set("ClientAuth/AuthType", "uint", 1)
            set("ClientAuth/HashedPassword", "byte", SeNative.nativeHashPassword("vpn", "vpn"))
        }
        return SeNative.nativeCfgCompose(triples.values.flatten().toTypedArray())
    }
}
