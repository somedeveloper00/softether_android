package org.softether.android

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.softether.android.directory.DirectorySnapshot
import org.softether.android.directory.GateRepository
import org.softether.android.directory.Relay
import org.softether.android.directory.RelayLatency
import org.softether.android.directory.RelayProbe
import org.softether.android.directory.TcpRelayProbe
import java.util.Locale

internal enum class Sort(@StringRes val title: Int, val order: Comparator<Relay>) {
    SCORE(R.string.sort_score, compareBy(nullsLast(reverseOrder<Long>())) { it.score }),
    COUNTRY(R.string.sort_country, compareBy { it.country.lowercase() }),
    PING(R.string.sort_ping, compareBy(nullsLast(naturalOrder<Int>())) { it.ping }),
    SPEED(R.string.sort_speed, compareBy(nullsLast(reverseOrder<Long>())) { it.speed }),
    SESSIONS(R.string.sort_sessions, compareBy(nullsLast(naturalOrder<Int>())) { it.sessions }),
    TCP(R.string.sort_tcp, compareBy { it.host }),
    UDP(R.string.sort_udp, compareBy { it.host });

    val responsiveOnly get() = this == TCP || this == UDP
}

internal data class BrowserState(
    val snapshot: DirectorySnapshot? = null,
    val refreshing: Boolean = true,
    val failed: Boolean = false,
)


internal class BrowserModel(application: Application) : AndroidViewModel(application) {
    private val repository = GateRepository(application)
    private val settings = application.getSharedPreferences("browser", 0)
    val browser = MutableStateFlow(BrowserState())
    val query = MutableStateFlow("")
    val displayLocale = MutableStateFlow<Locale>(AppLanguage.localized(application).resources.configuration.locales[0])
    private val liveLatency = MutableStateFlow<Map<String, RelayLatency>>(emptyMap())
    val latency = liveLatency.asStateFlow()
    private val activePings = MutableStateFlow<Set<String>>(emptySet())
    val pinging = activePings.asStateFlow()
    val sort = MutableStateFlow(Sort.entries.firstOrNull { it.name == settings.getString("sort", "") } ?: Sort.SCORE)
    val probeProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    private val probeResults = MutableStateFlow<Map<Relay, Long>>(emptyMap())
    val relays = combine(browser, query, sort, displayLocale, probeResults) { state, text, order, locale, results ->
        val term = text.trim()
        state.snapshot?.relays.orEmpty().asSequence()
            .filter { !order.responsiveOnly || it in results }
            .filter {
                it.host.contains(term, true) || it.country.contains(term, true) || it.ip.contains(term) ||
                    it.displayCountry(locale).contains(term, true)
            }
            .sortedWith(if (order.responsiveOnly) compareBy<Relay> { results[it] }.thenBy { it.ip }
                else order.order.thenBy { it.host }.thenBy { it.ip })
            .toList()
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            browser.value = browser.value.copy(snapshot = repository.cached())
            updateDirectory()
        }
    }

    fun refresh() {
        if (browser.value.refreshing) return
        browser.value = browser.value.copy(refreshing = true, failed = false)
        viewModelScope.launch { updateDirectory() }
    }

    suspend fun awaitRelays(): List<Relay> {
        val cached = browser.value.snapshot?.relays.orEmpty()
        if (cached.isNotEmpty()) return cached
        if (!browser.value.refreshing) refresh()
        return browser.first { !it.refreshing }.snapshot?.relays.orEmpty()
    }

    fun sortBy(order: Sort) {
        if (sort.value != order) probeResults.value = emptyMap()
        sort.value = order
        settings.edit().putString("sort", order.name).apply()
    }

    fun isBuiltInMirror(url: String) = repository.isBuiltInMirror(url)

    fun ping(relay: Relay) {
        if (relay.ip in activePings.value) return
        activePings.value += relay.ip
        liveLatency.value -= relay.ip
        viewModelScope.launch {
            try {
                liveLatency.value += relay.ip to RelayProbe.measure(relay)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                liveLatency.value += relay.ip to RelayLatency(null, null)
            } finally {
                activePings.value -= relay.ip
            }
        }
    }

    suspend fun findResponsiveRelays(order: Sort) {
        val tcp = order == Sort.TCP
        val certificates = getApplication<Application>().getSharedPreferences("relay-certificates", 0)
        val candidates = browser.value.snapshot?.relays.orEmpty().filter {
            if (tcp) it.tcp != null else it.udpPort != null
        }
        val results = mutableMapOf<Relay, Long>()
        var checked = 0
        liveLatency.value = emptyMap()
        probeResults.value = emptyMap()
        probeProgress.value = 0 to candidates.size
        try {
            for (batch in candidates.chunked(12)) {
                val replies = coroutineScope {
                    batch.map { relay ->
                        async {
                            val ms = if (tcp) TcpRelayProbe.measure(relay, certificates.getString(relay.ip, null))
                                else RelayProbe.directUdp(relay)
                            relay to ms
                        }
                    }.awaitAll()
                }
                for ((relay, ms) in replies) if (ms != null) results[relay] = ms
                liveLatency.value = results.entries.associate { (relay, ms) ->
                    relay.ip to if (tcp) RelayLatency(ms, null) else RelayLatency(null, ms)
                }
                probeResults.value = results.toMap()
                checked += batch.size
                probeProgress.value = checked to candidates.size
            }
        } finally {
            probeProgress.value = null
        }
    }

    private suspend fun updateDirectory() {
        try {
            browser.value = BrowserState(repository.refresh(), refreshing = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            browser.value = browser.value.copy(refreshing = false, failed = true)
        }
    }
}
