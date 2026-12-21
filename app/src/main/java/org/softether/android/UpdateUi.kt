package org.softether.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.softether.android.update.UpdatePhase
import org.softether.android.update.UpdateState

@Composable
internal fun UpdateControls(handedness: Handedness, state: UpdateState, check: () -> Unit, showUpdate: () -> Unit) {
    if (state.phase != UpdatePhase.IDLE) Text(updateMessage(state))
    HandedActions(handedness) {
        if (state.release != null) {
            TextButton(onClick = showUpdate) { Text(stringResource(R.string.update_view_changes)) }
        }
        TextButton(onClick = check, enabled = !state.busy) { Text(stringResource(R.string.update_check)) }
    }
}

@Composable
internal fun UpdatePrompt(handedness: Handedness, state: UpdateState, open: () -> Unit, dismiss: () -> Unit) {
    val release = state.release ?: return
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.update_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.update_version_range, BuildConfig.VERSION_NAME, release.version))
                Text(release.changelog?.takeIf { it.isNotBlank() } ?: stringResource(R.string.update_no_notes))
            }
        },
        confirmButton = {
            HandedActions(handedness) {
                TextButton(onClick = dismiss) { Text(stringResource(R.string.update_later)) }
                TextButton(onClick = open) { Text(stringResource(R.string.update_open_release)) }
            }
        },
    )
}

@Composable
private fun updateMessage(state: UpdateState): String = when (state.phase) {
    UpdatePhase.IDLE -> ""
    UpdatePhase.CHECKING -> stringResource(R.string.update_checking)
    UpdatePhase.CURRENT -> stringResource(R.string.update_current)
    UpdatePhase.AVAILABLE -> stringResource(R.string.update_available, checkNotNull(state.release).version)
    UpdatePhase.CHECK_FAILED -> stringResource(R.string.update_check_failed)
}
