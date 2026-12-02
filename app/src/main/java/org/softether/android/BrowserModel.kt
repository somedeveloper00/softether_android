package org.softether.android

import android.app.Application
import android.os.SystemClock
import androidx.annotation.StringRes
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
import org.softether.android.directory.BackupMirror
import org.softether.android.directory.GateRepository
import org.softether.android.directory.Relay
import org.softether.android.directory.RelayLatency
import org.softether.android.directory.RelayProbe
import java.util.Locale

internal enum class Sort(@StringRes val title: Int, val order: Comparator<Relay>) {
    SCORE(R.string.sort_score, compareBy(nullsLast(reverseOrder<Long>())) { it.score }),
    COUNTRY(R.string.sort_country, compareBy { it.country.lowercase() }),
    PING(R.string.sort_ping, compareBy(nullsLast(naturalOrder<Int>())) { it.ping }),
    SPEED(R.string.sort_speed, compareBy(nullsLast(reverseOrder<Long>())) { it.speed }),
    SESSIONS(R.string.sort_sessions, compareBy(nullsLast(naturalOrder<Int>())) { it.sessions }),
}

internal data class BrowserState(
    val snapshot: DirectorySnapshot? = null,
    val refreshing: Boolean = true,
    val failed: Boolean = false,
)

internal enum class MirrorRefresh { IDLE, REFRESHING, UPDATED, FAILED }

internal class BrowserModel(application: Application) : AndroidViewModel(application) {
    private val repository = GateRepository(application)
    private val settings = application.getSharedPreferences("browser", 0)
    val mirrors = repository.mirrors
    private val mirrorRefreshState = MutableStateFlow(MirrorRefresh.IDLE)
    val mirrorRefresh = mirrorRefreshState.asStateFlow()
    val browser = MutableStateFlow(BrowserState())
    val query = MutableStateFlow("")
    val displayLocale = MutableStateFlow<Locale>(AppLanguage.localized(application).resources.configuration.locales[0])
    private val liveLatency = MutableStateFlow<Map<String, RelayLatency>>(emptyMap())
    val latency = liveLatency.asStateFlow()
    val sort = MutableStateFlow(Sort.entries.firstOrNull { it.name == settings.getString("sort", "") } ?: Sort.SCORE)
    val relays = combine(browser, query, sort, displayLocale) { state, text, order, locale ->
        val term = text.trim()
        state.snapshot?.relays.orEmpty().asSequence()
            .filter {
                it.host.contains(term, true) || it.country.contains(term, true) || it.ip.contains(term) ||
                    it.displayCountry(locale).contains(term, true)
            }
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
    fun removeMirror(mirror: BackupMirror) = repository.removeMirror(mirror)
    fun isBuiltInMirror(url: String) = repository.isBuiltInMirror(url)

    fun refreshMirrors() {
        if (mirrorRefreshState.value == MirrorRefresh.REFRESHING) return
        mirrorRefreshState.value = MirrorRefresh.REFRESHING
        viewModelScope.launch {
            mirrorRefreshState.value = try {
                if (repository.refreshMirrors()) MirrorRefresh.UPDATED else MirrorRefresh.FAILED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                MirrorRefresh.FAILED
            }
        }
    }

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
