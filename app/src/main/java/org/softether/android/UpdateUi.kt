package org.softether.android

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.softether.android.update.UpdatePhase
import org.softether.android.update.UpdateState

@Composable
internal fun UpdateControls(state: UpdateState, check: () -> Unit, download: () -> Unit, install: () -> Unit) {
    if (state.phase != UpdatePhase.IDLE) Text(updateMessage(state))
    UpdateAction(state, download, install)
    TextButton(onClick = check, enabled = !state.busy) { Text(stringResource(R.string.update_check)) }
}

@Composable
internal fun UpdatePrompt(state: UpdateState, download: () -> Unit, install: () -> Unit, dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.update_title)) },
        text = { Text(updateMessage(state)) },
        confirmButton = { UpdateAction(state, download, install) },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.update_later)) } },
    )
}

@Composable
private fun UpdateAction(state: UpdateState, download: () -> Unit, install: () -> Unit) {
    when (state.phase) {
        UpdatePhase.AVAILABLE, UpdatePhase.DOWNLOAD_FAILED ->
            TextButton(onClick = download) { Text(stringResource(R.string.update_download)) }
        UpdatePhase.READY ->
            TextButton(onClick = install) { Text(stringResource(R.string.update_install)) }
        else -> Unit
    }
}

@Composable
private fun updateMessage(state: UpdateState): String = when (state.phase) {
    UpdatePhase.IDLE -> ""
    UpdatePhase.CHECKING -> stringResource(R.string.update_checking)
    UpdatePhase.CURRENT -> stringResource(R.string.update_current)
    UpdatePhase.AVAILABLE -> stringResource(R.string.update_available, checkNotNull(state.release).version)
    UpdatePhase.DOWNLOADING -> stringResource(R.string.update_downloading)
    UpdatePhase.READY -> stringResource(R.string.update_ready)
    UpdatePhase.CHECK_FAILED -> stringResource(R.string.update_check_failed)
    UpdatePhase.DOWNLOAD_FAILED -> stringResource(R.string.update_download_failed)
}
