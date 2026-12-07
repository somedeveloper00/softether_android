package org.softether.android.update

import android.app.Application
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.softether.android.BuildConfig

internal enum class UpdatePhase { IDLE, CHECKING, CURRENT, AVAILABLE, CHECK_FAILED, DOWNLOADING, READY, DOWNLOAD_FAILED }

internal data class UpdateState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val release: AppRelease? = null,
    val showPrompt: Boolean = false,
    val apk: Uri? = null,
    val openWhenReady: Boolean = false,
) {
    val busy get() = phase == UpdatePhase.CHECKING || phase == UpdatePhase.DOWNLOADING
}

internal class UpdateModel(application: Application) : AndroidViewModel(application) {
    private val updates = GitHubUpdates(application)
    private val mutableState = MutableStateFlow(UpdateState())
    val state = mutableState.asStateFlow()
    val supported = !BuildConfig.DEBUG && "arm64-v8a" in Build.SUPPORTED_ABIS

    init {
        check()
    }

    fun check() {
        if (!supported || state.value.busy) return
        val previous = state.value
        mutableState.value = UpdateState(UpdatePhase.CHECKING)
        viewModelScope.launch {
            try {
                mutableState.value = withContext(Dispatchers.IO) {
                    val release = updates.check() ?: return@withContext UpdateState(UpdatePhase.CURRENT)
                    val saved = previous.apk
                    if (previous.release?.asset == release.asset && saved != null &&
                        updates.hasSavedApk(saved, release.asset.size)
                    ) {
                        previous.copy(release = release, showPrompt = true, openWhenReady = false)
                    } else {
                        UpdateState(UpdatePhase.AVAILABLE, release, showPrompt = true)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = if (previous.release == null) {
                    previous.copy(phase = UpdatePhase.CHECK_FAILED, showPrompt = false)
                } else {
                    previous
                }
            }
        }
    }

    fun showPrompt() {
        if (state.value.release != null) mutableState.value = state.value.copy(showPrompt = true)
    }

    fun dismissPrompt() {
        mutableState.value = state.value.copy(showPrompt = false, openWhenReady = false)
    }

    fun consumeOpenRequest(): Uri? {
        val current = state.value
        if (current.openWhenReady) mutableState.value = current.copy(openWhenReady = false)
        return current.apk
    }

    fun download() {
        val current = state.value
        val release = current.release ?: return
        if (current.busy) return
        mutableState.value = current.copy(phase = UpdatePhase.DOWNLOADING, apk = null)
        viewModelScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) { updates.saveToDownloads(updates.download(release)) }
                mutableState.value = state.value.copy(
                    phase = UpdatePhase.READY,
                    apk = apk,
                    openWhenReady = state.value.showPrompt,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = state.value.copy(phase = UpdatePhase.DOWNLOAD_FAILED)
            }
        }
    }
}
