package org.softether.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HandedActions(
    handedness: Handedness,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier.fillMaxWidth(),
        // The preferred hand specifies a physical edge, independent of the app language.
        horizontalArrangement = when (handedness) {
            Handedness.LEFT -> Arrangement.Absolute.Left
            Handedness.RIGHT -> Arrangement.Absolute.Right
        },
    ) { content() }
}

@Composable
internal fun HandednessPrompt(choose: (Handedness) -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.handedness)) },
        text = { Text(stringResource(R.string.handedness_prompt)) },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (hand in Handedness.entries) {
                    OutlinedButton(onClick = { choose(hand) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(hand.title))
                    }
                }
            }
        },
    )
}
