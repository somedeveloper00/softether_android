package org.softether.android

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.softether.android.directory.DirectorySnapshot
import org.softether.android.directory.GateRepository
import org.softether.android.directory.Relay
import org.softether.android.directory.RelayLatency
import org.softether.android.directory.RelayProbe

internal enum class Sort(val title: String, val order: Comparator<Relay>) {
    SCORE("VPN Gate score", compareBy(nullsLast(reverseOrder<Long>())) { it.score }),
    COUNTRY("Country", compareBy { it.country.lowercase() }),
    PING("Reported ping", compareBy(nullsLast(naturalOrder<Int>())) { it.ping }),
    SPEED("Throughput", compareBy(nullsLast(reverseOrder<Long>())) { it.speed }),
    SESSIONS("Sessions", compareBy(nullsLast(naturalOrder<Int>())) { it.sessions }),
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
    private val liveLatency = MutableStateFlow<Map<String, RelayLatency>>(emptyMap())
    val latency = liveLatency.asStateFlow()
    val sort = MutableStateFlow(Sort.entries.firstOrNull { it.name == settings.getString("sort", "") } ?: Sort.SCORE)
    val relays = combine(browser, query, sort) { state, text, order ->
        val term = text.trim()
        state.snapshot?.relays.orEmpty().asSequence()
            .filter { it.host.contains(term, true) || it.country.contains(term, true) || it.ip.contains(term) }
            .sortedWith(order.order.thenBy { it.host }.thenBy { it.ip })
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

    fun sortBy(order: Sort) {
        sort.value = order
        settings.edit().putString("sort", order.name).apply()
    }

    fun addMirror(input: String) = repository.addMirror(input)

    suspend fun measureVisible(relays: Flow<List<Relay>>) {
        relays.collectLatest { visible ->
            liveLatency.value = liveLatency.value.filterKeys { ip -> visible.any { it.ip == ip } }
            if (visible.isEmpty()) return@collectLatest
            delay(150)
            while (true) {
                val started = SystemClock.elapsedRealtime()
                liveLatency.value = coroutineScope {
                    visible.map { relay -> async { relay.ip to RelayProbe.measure(relay) } }.awaitAll().toMap()
                }
                delay((10_000L - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(0))
            }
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
