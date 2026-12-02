package org.softether.android

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.softether.android.update.UpdatePhase
import org.softether.android.update.UpdateState

@Composable
internal fun UpdateControls(state: UpdateState, check: () -> Unit, openLink: () -> Unit) {
    if (state.phase != UpdatePhase.IDLE) Text(updateMessage(state))
    if (state.phase == UpdatePhase.AVAILABLE) UpdateDownloadButton(openLink)
    TextButton(onClick = check, enabled = !state.busy) { Text(stringResource(R.string.update_check)) }
}

@Composable
internal fun UpdatePrompt(state: UpdateState, openLink: () -> Unit, dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.update_title)) },
        text = { Text(updateMessage(state)) },
        confirmButton = { UpdateDownloadButton(openLink) },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.update_later)) } },
    )
}

@Composable
private fun UpdateDownloadButton(openLink: () -> Unit) {
    TextButton(onClick = openLink) { Text(stringResource(R.string.update_download)) }
}

@Composable
private fun updateMessage(state: UpdateState): String = when (state.phase) {
    UpdatePhase.IDLE -> ""
    UpdatePhase.CHECKING -> stringResource(R.string.update_checking)
    UpdatePhase.CURRENT -> stringResource(R.string.update_current)
    UpdatePhase.AVAILABLE -> stringResource(R.string.update_available, checkNotNull(state.release).version)
    UpdatePhase.CHECK_FAILED -> stringResource(R.string.update_check_failed)
}
