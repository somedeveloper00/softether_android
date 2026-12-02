package org.softether.android.update

import android.app.Application
import android.os.Build
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.softether.android.BuildConfig
import java.util.concurrent.TimeUnit

internal enum class UpdatePhase { IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, READY, CHECK_FAILED, DOWNLOAD_FAILED }

internal data class UpdateState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val release: AppRelease? = null,
    val showPrompt: Boolean = false,
) {
    val busy get() = phase == UpdatePhase.CHECKING || phase == UpdatePhase.DOWNLOADING
}

internal class UpdateModel(application: Application) : AndroidViewModel(application) {
    private val updates = GitHubUpdates(application)
    private val preferences = application.getSharedPreferences("app-updates", Application.MODE_PRIVATE)
    private val mutableState = MutableStateFlow(UpdateState())
    val state = mutableState.asStateFlow()
    val supported = !BuildConfig.DEBUG && "arm64-v8a" in Build.SUPPORTED_ABIS
    val apk get() = updates.apk

    fun checkAutomatically() {
        val now = System.currentTimeMillis()
        val lastCheck = preferences.getLong("last_check", 0L)
        if (now - lastCheck in 0 until TimeUnit.DAYS.toMillis(1)) return
        check(manual = false)
    }

    fun checkManually() = check(manual = true)

    private fun check(manual: Boolean) {
        if (!supported || state.value.busy) return
        val previous = state.value
        mutableState.value = UpdateState(UpdatePhase.CHECKING)
        preferences.edit().putLong("last_check", System.currentTimeMillis()).apply()
        viewModelScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { updates.check() }
                mutableState.value = if (release == null) {
                    UpdateState(UpdatePhase.CURRENT)
                } else {
                    val ready = previous.phase == UpdatePhase.READY && previous.release == release && apk.isFile
                    UpdateState(
                        if (ready) UpdatePhase.READY else UpdatePhase.AVAILABLE,
                        release,
                        showPrompt = !manual && preferences.getString("dismissed_version", null) != release.version,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = if (manual || previous.release == null) {
                    previous.copy(phase = UpdatePhase.CHECK_FAILED, showPrompt = false)
                } else {
                    previous
                }
            }
        }
    }

    fun download() {
        val release = state.value.release ?: return
        if (state.value.busy) return
        mutableState.value = state.value.copy(phase = UpdatePhase.DOWNLOADING)
        viewModelScope.launch {
            val phase = try {
                withContext(Dispatchers.IO) { updates.download(release) }
                UpdatePhase.READY
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                UpdatePhase.DOWNLOAD_FAILED
            }
            mutableState.value = state.value.copy(phase = phase)
        }
    }

    fun dismissPrompt() {
        val release = state.value.release ?: return
        preferences.edit().putString("dismissed_version", release.version).apply()
        mutableState.value = state.value.copy(showPrompt = false)
    }
}

class UpdateFileProvider : FileProvider()
