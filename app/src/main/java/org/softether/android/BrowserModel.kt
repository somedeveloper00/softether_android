package org.softether.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.softether.android.directory.DirectorySnapshot
import org.softether.android.directory.GateRepository
import org.softether.android.directory.Relay

internal enum class Sort(val title: String, val order: Comparator<Relay>) {
    SCORE("VPN Gate score", compareBy(nullsLast(reverseOrder<Long>())) { it.score }),
    COUNTRY("Country", compareBy { it.country.lowercase() }),
    PING("Ping", compareBy(nullsLast(naturalOrder<Int>())) { it.ping }),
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
