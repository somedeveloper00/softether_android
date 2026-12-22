package org.softether.android

import android.app.Application
import android.net.VpnService
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.softether.android.directory.Relay

internal enum class AutoConnectOrder { SCORE, SPEED }

internal data class AutoConnectCandidate(
    val relay: Relay,
    val transport: Transport,
    val attempt: Int,
    val order: AutoConnectOrder,
    val timeoutMs: Long?,
)

internal enum class AutoConnectStage {
    IDLE,
    LOADING_SERVERS,
    CONNECTING,
    FAILED,
}

internal enum class AutoConnectFailure {
    NO_SERVERS,
    EXHAUSTED,
    ALL_COUNTRIES_SKIPPED,
    PERMISSION_REVOKED,
    BACKGROUND_RESTRICTED,
}

internal data class SkippedCountry(
    val key: String,
    val relay: Relay,
)

internal data class AutoConnectState(
    val stage: AutoConnectStage = AutoConnectStage.IDLE,
    val candidate: AutoConnectCandidate? = null,
    val switching: Boolean = false,
    val waitingForNetwork: Boolean = false,
    val totalEligible: Int = 0,
    val triedCount: Int = 0,
    val remainingTimeoutMs: Long? = null,
    val elapsedAttemptMs: Long = 0L,
    val skippedCountries: List<SkippedCountry> = emptyList(),
    val lastError: String? = null,
    val failure: AutoConnectFailure? = null,
    val connectedRelay: Relay? = null,
) {
    val running get() = stage == AutoConnectStage.LOADING_SERVERS || stage == AutoConnectStage.CONNECTING
}

internal object AutoConnectPlanner {
    const val FULL_TIMEOUT_ATTEMPTS = 2
    const val SCORE_ORDER_ATTEMPTS = 10
    const val FAST_TIMEOUT_MS = 5_000L

    fun orderForAttempt(attempt: Int): AutoConnectOrder =
        if (attempt <= SCORE_ORDER_ATTEMPTS) AutoConnectOrder.SCORE else AutoConnectOrder.SPEED

    fun timeoutForAttempt(attempt: Int): Long? =
        if (attempt <= FULL_TIMEOUT_ATTEMPTS) null else FAST_TIMEOUT_MS

    fun preferredTransport(relay: Relay): Transport? = when {
        relay.tcp != null -> Transport.TCP
        relay.udp -> Transport.UDP
        else -> null
    }

    fun countryKey(relay: Relay): String? {
        relay.flagCode()?.let { return it }
        return relay.country.trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
    }

    fun nextCandidate(
        relays: List<Relay>,
        attempt: Int,
        triedIps: Set<String>,
        skippedCountries: Set<String>,
    ): AutoConnectCandidate? {
        val order = orderForAttempt(attempt)
        val comparator = when (order) {
            AutoConnectOrder.SCORE -> Sort.SCORE.order
            AutoConnectOrder.SPEED -> Sort.SPEED.order
        }.thenBy { it.host }.thenBy { it.ip }
        val relay = relays.asSequence()
            .filter { it.ip !in triedIps }
            .filter { preferredTransport(it) != null }
            .filter { candidate ->
                val key = countryKey(candidate)
                key == null || key !in skippedCountries
            }
            .sortedWith(comparator)
            .firstOrNull() ?: return null
        val transport = preferredTransport(relay) ?: return null
        return AutoConnectCandidate(
            relay = relay,
            transport = transport,
            attempt = attempt,
            order = order,
            timeoutMs = timeoutForAttempt(attempt),
        )
    }
}

internal class AutoConnectRunner(
    private val engineState: StateFlow<TunnelState>,
    private val connect: (Relay, Transport, Long) -> Boolean,
    private val stop: () -> Unit,
    private val hasVpnPermission: () -> Boolean,
    private val nextAttemptId: () -> Long,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val tickMs: Long = 100L,
    private val handoffTimeoutMs: Long = 15_000L,
) {
    companion object {
        private const val REVOKED_ERROR = "VPN permission was revoked."
        private const val TIMEOUT_ERROR = "Relay connection timed out."
    }

    private val mutableState = MutableStateFlow(AutoConnectState())
    val state = mutableState.asStateFlow()

    private val skippedKeys = MutableStateFlow<Set<String>>(emptySet())
    private val skippedListLock = Any()
    private val skippedList = mutableListOf<SkippedCountry>()

    @Volatile private var activeAttemptId: Long = 0L

    fun skipCountry(expectedCountryKey: String? = null) {
        val current = mutableState.value
        if (current.stage != AutoConnectStage.CONNECTING) return
        val relay = current.candidate?.relay ?: return
        val key = AutoConnectPlanner.countryKey(relay) ?: return
        if (expectedCountryKey != null && key != expectedCountryKey) return
        synchronized(skippedListLock) {
            if (key in skippedKeys.value) return
            skippedList += SkippedCountry(key, relay)
            skippedKeys.value = skippedKeys.value + key
        }
    }

    fun reset(connectedRelay: Relay? = null) {
        activeAttemptId = 0L
        mutableState.value = AutoConnectState(connectedRelay = connectedRelay)
    }

    fun currentAttemptId(): Long = activeAttemptId

    suspend fun run(
        currentRelays: () -> List<Relay>,
        awaitRelays: suspend () -> List<Relay>,
    ) {
        if (engineState.value.active) return
        synchronized(skippedListLock) {
            skippedList.clear()
            skippedKeys.value = emptySet()
        }
        activeAttemptId = 0L
        var relays = currentRelays()
        if (relays.isEmpty()) {
            mutableState.value = AutoConnectState(stage = AutoConnectStage.LOADING_SERVERS)
            relays = awaitRelays()
        }
        val initialEligible = relays.filter { AutoConnectPlanner.preferredTransport(it) != null }
        if (initialEligible.isEmpty()) {
            mutableState.value = AutoConnectState(
                stage = AutoConnectStage.FAILED,
                failure = AutoConnectFailure.NO_SERVERS,
            )
            return
        }

        val triedIps = mutableSetOf<String>()
        var attemptNumber = 1
        var lastError: String? = null
        var previousAttemptId = engineState.value.attemptId
        var previousWasActive = false

        try {
            while (true) {
                if (!hasVpnPermission()) {
                    if (previousWasActive || engineState.value.active) stop()
                    mutableState.value = AutoConnectState(
                        stage = AutoConnectStage.FAILED,
                        totalEligible = initialEligible.size,
                        triedCount = triedIps.size,
                        skippedCountries = snapshotSkipped(),
                        lastError = lastError,
                        failure = AutoConnectFailure.PERMISSION_REVOKED,
                    )
                    return
                }

                val pool = currentRelays().takeIf { it.isNotEmpty() } ?: relays
                val eligiblePool = pool.filter { AutoConnectPlanner.preferredTransport(it) != null }
                val totalEligible = eligiblePool.size.coerceAtLeast(triedIps.size)
                val skipped = skippedKeys.value
                val candidate = AutoConnectPlanner.nextCandidate(
                    relays = eligiblePool,
                    attempt = attemptNumber,
                    triedIps = triedIps,
                    skippedCountries = skipped,
                )
                if (candidate == null) {
                    if (previousWasActive || (engineState.value.active && engineState.value.attemptId == activeAttemptId)) {
                        stop()
                    }
                    val hadUntriedInSkippedCountries = eligiblePool.any { relay ->
                        relay.ip !in triedIps && AutoConnectPlanner.countryKey(relay)?.let { it in skipped } == true
                    }
                    mutableState.value = AutoConnectState(
                        stage = AutoConnectStage.FAILED,
                        totalEligible = totalEligible,
                        triedCount = triedIps.size,
                        skippedCountries = snapshotSkipped(),
                        lastError = lastError,
                        failure = if (hadUntriedInSkippedCountries) {
                            AutoConnectFailure.ALL_COUNTRIES_SKIPPED
                        } else {
                            AutoConnectFailure.EXHAUSTED
                        },
                    )
                    return
                }

                triedIps += candidate.relay.ip
                val attemptId = nextAttemptId()
                activeAttemptId = attemptId
                val currentAttemptState = AutoConnectState(
                    stage = AutoConnectStage.CONNECTING,
                    candidate = candidate,
                    switching = previousWasActive,
                    waitingForNetwork = false,
                    totalEligible = totalEligible,
                    triedCount = triedIps.size,
                    remainingTimeoutMs = candidate.timeoutMs,
                    elapsedAttemptMs = 0L,
                    skippedCountries = snapshotSkipped(),
                    lastError = lastError,
                )
                mutableState.value = currentAttemptState

                val started = connect(candidate.relay, candidate.transport, attemptId)
                if (!started) {
                    mutableState.value = AutoConnectState(
                        stage = AutoConnectStage.FAILED,
                        totalEligible = totalEligible,
                        triedCount = triedIps.size,
                        skippedCountries = snapshotSkipped(),
                        lastError = lastError,
                        failure = AutoConnectFailure.BACKGROUND_RESTRICTED,
                    )
                    return
                }

                when (val outcome = awaitAttempt(candidate, attemptId, previousAttemptId, previousWasActive, currentAttemptState)) {
                    AttemptOutcome.Connected -> {
                        activeAttemptId = 0L
                        mutableState.value = AutoConnectState(
                            stage = AutoConnectStage.IDLE,
                            skippedCountries = snapshotSkipped(),
                            connectedRelay = candidate.relay,
                        )
                        return
                    }
                    is AttemptOutcome.Failed -> {
                        lastError = outcome.error
                        previousAttemptId = attemptId
                        previousWasActive = false
                        attemptNumber++
                    }
                    AttemptOutcome.TimedOut -> {
                        lastError = TIMEOUT_ERROR
                        previousAttemptId = attemptId
                        previousWasActive = engineState.value.active
                        attemptNumber++
                    }
                    AttemptOutcome.SkippedCountry -> {
                        previousAttemptId = attemptId
                        previousWasActive = engineState.value.active
                    }
                    AttemptOutcome.CancelledExternally -> {
                        activeAttemptId = 0L
                        mutableState.value = AutoConnectState(stage = AutoConnectStage.IDLE)
                        return
                    }
                    AttemptOutcome.Superseded -> {
                        activeAttemptId = 0L
                        mutableState.value = AutoConnectState(stage = AutoConnectStage.IDLE)
                        return
                    }
                    AttemptOutcome.PermissionRevoked -> {
                        activeAttemptId = 0L
                        mutableState.value = AutoConnectState(
                            stage = AutoConnectStage.FAILED,
                            totalEligible = totalEligible,
                            triedCount = triedIps.size,
                            skippedCountries = snapshotSkipped(),
                            lastError = REVOKED_ERROR,
                            failure = AutoConnectFailure.PERMISSION_REVOKED,
                        )
                        return
                    }
                }
            }
        } finally {
            activeAttemptId = 0L
        }
    }

    private fun snapshotSkipped(): List<SkippedCountry> = synchronized(skippedListLock) { skippedList.toList() }

    private sealed interface AttemptOutcome {
        data object Connected : AttemptOutcome
        data class Failed(val error: String?) : AttemptOutcome
        data object TimedOut : AttemptOutcome
        data object SkippedCountry : AttemptOutcome
        data object CancelledExternally : AttemptOutcome
        data object PermissionRevoked : AttemptOutcome
        data object Superseded : AttemptOutcome
    }

    private suspend fun awaitAttempt(
        candidate: AutoConnectCandidate,
        attemptId: Long,
        previousAttemptId: Long,
        previousWasActive: Boolean,
        baseState: AutoConnectState,
    ): AttemptOutcome {
        val countryKey = AutoConnectPlanner.countryKey(candidate.relay)
        val handoffStart = nowMs()
        while (true) {
            val currentSkipped = skippedKeys.value
            if (countryKey != null && countryKey in currentSkipped) return AttemptOutcome.SkippedCountry
            val state = engineState.value
            if (state.attemptId == attemptId) break
            if (state.error == REVOKED_ERROR) return AttemptOutcome.PermissionRevoked
            if (state.active && (!previousWasActive || state.attemptId != previousAttemptId)) {
                return AttemptOutcome.Superseded
            }
            if (previousWasActive && state.attemptId == previousAttemptId && !state.active && state.error == null) {
                return AttemptOutcome.CancelledExternally
            }
            if (nowMs() - handoffStart >= handoffTimeoutMs) return AttemptOutcome.TimedOut
            awaitChangeOrTick(state, currentSkipped)
        }

        var activeElapsedMs = 0L
        var lastTickAt = nowMs()
        var wasWaiting = false
        while (true) {
            val currentSkipped = skippedKeys.value
            if (countryKey != null && countryKey in currentSkipped) return AttemptOutcome.SkippedCountry
            val state = engineState.value
            if (state.attemptId != attemptId) {
                return when {
                    state.active -> AttemptOutcome.Superseded
                    state.error == REVOKED_ERROR -> AttemptOutcome.PermissionRevoked
                    else -> AttemptOutcome.CancelledExternally
                }
            }
            if (!state.active) {
                return when {
                    state.error == REVOKED_ERROR -> AttemptOutcome.PermissionRevoked
                    state.error != null -> AttemptOutcome.Failed(state.error)
                    else -> AttemptOutcome.CancelledExternally
                }
            }
            when (state.phase) {
                TunnelPhase.CONNECTED -> return AttemptOutcome.Connected
                TunnelPhase.DISCONNECTING, TunnelPhase.PAUSING, TunnelPhase.PAUSED -> {
                    return AttemptOutcome.CancelledExternally
                }
                TunnelPhase.WAITING_FOR_NETWORK -> {
                    lastTickAt = nowMs()
                    if (!wasWaiting || mutableState.value.switching) {
                        wasWaiting = true
                        mutableState.value = baseState.copy(
                            switching = false,
                            waitingForNetwork = true,
                            elapsedAttemptMs = activeElapsedMs,
                            remainingTimeoutMs = candidate.timeoutMs?.let { (it - activeElapsedMs).coerceAtLeast(0L) },
                            skippedCountries = snapshotSkipped(),
                        )
                    }
                }
                TunnelPhase.CONNECTING, TunnelPhase.RECONNECTING -> {
                    val now = nowMs()
                    if (!wasWaiting) {
                        activeElapsedMs += (now - lastTickAt).coerceAtLeast(0L)
                    }
                    lastTickAt = now
                    wasWaiting = false
                    val remaining = candidate.timeoutMs?.let { (it - activeElapsedMs).coerceAtLeast(0L) }
                    mutableState.value = baseState.copy(
                        switching = false,
                        waitingForNetwork = false,
                        elapsedAttemptMs = activeElapsedMs,
                        remainingTimeoutMs = remaining,
                        skippedCountries = snapshotSkipped(),
                    )
                    if (candidate.timeoutMs != null && activeElapsedMs >= candidate.timeoutMs) {
                        val latest = engineState.value
                        if (latest.attemptId == attemptId && latest.active && latest.phase == TunnelPhase.CONNECTED) {
                            return AttemptOutcome.Connected
                        }
                        return AttemptOutcome.TimedOut
                    }
                }
            }
            awaitChangeOrTick(state, currentSkipped)
        }
    }

    private suspend fun awaitChangeOrTick(currentEngine: TunnelState, currentSkipped: Set<String>) {
        withTimeoutOrNull(tickMs) {
            combine(engineState, skippedKeys) { state, skipped -> state to skipped }
                .first { (state, skipped) -> state != currentEngine || skipped != currentSkipped }
        }
    }
}

internal class AutoConnectModel(application: Application) : AndroidViewModel(application) {
    private val attemptIds = AtomicLong(1L)
    private var job: Job? = null

    private val runner = AutoConnectRunner(
        engineState = VpnEngine.state,
        connect = { relay, transport, attemptId ->
            try {
                getApplication<Application>().startForegroundService(
                    VpnEngine.connectIntent(getApplication(), relay, transport, attemptId),
                )
                true
            } catch (_: IllegalStateException) {
                false
            } catch (_: SecurityException) {
                false
            }
        },
        stop = {
            runCatching {
                getApplication<Application>().startService(VpnEngine.stopIntent(getApplication()))
            }
        },
        hasVpnPermission = { VpnService.prepare(getApplication()) == null },
        nextAttemptId = attemptIds::getAndIncrement,
    )

    val state: StateFlow<AutoConnectState> = runner.state

    fun start(currentRelays: () -> List<Relay>, awaitRelays: suspend () -> List<Relay>) {
        if (job?.isActive == true || VpnEngine.state.value.active) return
        job = viewModelScope.launch {
            try {
                runner.run(currentRelays, awaitRelays)
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    fun skipCurrentCountry(countryKey: String? = null) {
        runner.skipCountry(countryKey)
    }

    fun cancel() {
        val wasRunning = job?.isActive == true || state.value.running
        job?.cancel()
        job = null
        runner.reset()
        if (wasRunning && VpnEngine.state.value.active) {
            runCatching {
                getApplication<Application>().startService(VpnEngine.stopIntent(getApplication()))
            }
        }
    }

    fun onManualConnect() {
        job?.cancel()
        job = null
        runner.reset()
    }

    override fun onCleared() {
        val wasRunning = job?.isActive == true || state.value.running
        val attemptId = runner.currentAttemptId()
        job?.cancel()
        job = null
        val engine = VpnEngine.state.value
        if (wasRunning && engine.active && engine.phase != TunnelPhase.CONNECTED &&
            (attemptId == 0L || engine.attemptId == attemptId)
        ) {
            runCatching {
                getApplication<Application>().startService(VpnEngine.stopIntent(getApplication()))
            }
        }
        super.onCleared()
    }
}
