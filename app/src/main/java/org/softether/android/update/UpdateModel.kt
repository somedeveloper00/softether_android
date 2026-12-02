package org.softether.android.update

import android.app.Application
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

internal enum class UpdatePhase { IDLE, CHECKING, CURRENT, AVAILABLE, CHECK_FAILED }

internal data class UpdateState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val release: AppRelease? = null,
    val showPrompt: Boolean = false,
) {
    val busy get() = phase == UpdatePhase.CHECKING
}

internal class UpdateModel(application: Application) : AndroidViewModel(application) {
    private val updates = GitHubUpdates()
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
                val release = withContext(Dispatchers.IO) { updates.check() }
                mutableState.value = if (release == null) {
                    UpdateState(UpdatePhase.CURRENT)
                } else {
                    UpdateState(
                        UpdatePhase.AVAILABLE,
                        release,
                        showPrompt = true,
                    )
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

    fun dismissPrompt() {
        mutableState.value = state.value.copy(showPrompt = false)
    }
}
