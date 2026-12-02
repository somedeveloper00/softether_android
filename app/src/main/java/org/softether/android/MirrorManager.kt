package org.softether.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.softether.android.directory.MirrorOrigin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MirrorManager(model: BrowserModel, back: () -> Unit) {
    val mirrors by model.mirrors.collectAsStateWithLifecycle()
    val refresh by model.mirrorRefresh.collectAsStateWithLifecycle()
    var addDialog by rememberSaveable { mutableStateOf(false) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.manage_mirrors)) },
            navigationIcon = { TextButton(onClick = back) { Text(stringResource(R.string.back)) } },
            actions = {
                TextButton(onClick = { addDialog = true }) { Text(stringResource(R.string.add_mirror)) }
            },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val status = when (refresh) {
                    MirrorRefresh.IDLE -> R.string.mirrors_intro
                    MirrorRefresh.REFRESHING -> R.string.mirrors_refreshing
                    MirrorRefresh.UPDATED -> R.string.mirrors_updated
                    MirrorRefresh.FAILED -> R.string.mirrors_refresh_failed
                }
                Text(stringResource(status), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = model::refreshMirrors, enabled = refresh != MirrorRefresh.REFRESHING) {
                    Text(stringResource(R.string.refresh))
                }
            }
            if (refresh == MirrorRefresh.REFRESHING) LinearProgressIndicator(Modifier.fillMaxWidth())
            HorizontalDivider()
            LazyColumn(Modifier.weight(1f)) {
                items(mirrors.filter { it.origin != MirrorOrigin.BUILT_IN }, key = { it.url }) { mirror ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(mirror.url, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr))
                            val origin = if (mirror.origin == MirrorOrigin.CUSTOM) R.string.mirror_custom
                                else R.string.mirror_discovered
                            Text(stringResource(origin), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { model.removeMirror(mirror) }) {
                            Text(stringResource(R.string.remove_mirror))
                        }
                    }
                    HorizontalDivider()
                }
                if (mirrors.any { it.origin == MirrorOrigin.BUILT_IN }) {
                    item {
                        Text(stringResource(R.string.mirror_built_in), Modifier.padding(16.dp),
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }

    if (addDialog) AddMirrorDialog(model::addMirror) { addDialog = false }
}

@Composable
private fun AddMirrorDialog(add: (String) -> Boolean, close: () -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.add_fallback_mirror)) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it; invalid = false },
                singleLine = true,
                label = { Text(stringResource(R.string.mirror_address)) },
                supportingText = { Text(stringResource(if (invalid) R.string.mirror_invalid else R.string.mirror_help)) },
                isError = invalid,
            )
        },
        confirmButton = {
            TextButton(enabled = input.isNotBlank(), onClick = {
                if (add(input)) close() else invalid = true
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}
