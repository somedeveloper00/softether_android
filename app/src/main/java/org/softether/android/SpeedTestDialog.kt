package org.softether.android

import android.net.ConnectivityManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.NumberFormat
import kotlinx.coroutines.flow.first
import org.softether.android.speedtest.SpeedTest
import org.softether.android.speedtest.SpeedTestController
import org.softether.android.speedtest.SpeedTestStage
import org.softether.android.speedtest.SpeedTestStatus

@Composable
internal fun SpeedTestAction() {
    var showDialog by remember { mutableStateOf(false) }
    TextButton(onClick = { showDialog = true }) { Text(stringResource(R.string.speed_test)) }
    if (showDialog) SpeedTestDialog(onDismiss = { showDialog = false })
}

@Composable
private fun SpeedTestDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember(context, scope) {
        SpeedTestController(context.getSystemService(ConnectivityManager::class.java), scope)
    }
    val status by controller.status.collectAsStateWithLifecycle()
    val close = {
        controller.close()
        onDismiss()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { close() }
    LaunchedEffect(Unit) {
        VpnEngine.state.first { !it.active || it.phase != TunnelPhase.CONNECTED }
        close()
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.speed_test)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (val current = status) {
                    SpeedTestStatus.Ready -> Text(stringResource(R.string.speed_test_description, SpeedTest.MAX_PAYLOAD_MB))
                    is SpeedTestStatus.Running -> {
                        Text(stringResource(when (current.progress.stage) {
                            SpeedTestStage.LATENCY -> R.string.speed_test_testing_latency
                            SpeedTestStage.DOWNLOAD -> R.string.speed_test_testing_download
                            SpeedTestStage.UPLOAD -> R.string.speed_test_testing_upload
                        }))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        with(current.progress) { SpeedTestResults(downloadMbps, uploadMbps, latencyMs, jitterMs) }
                    }
                    is SpeedTestStatus.Finished -> with(current.result) { SpeedTestResults(downloadMbps, uploadMbps, latencyMs, jitterMs) }
                    is SpeedTestStatus.Message -> Text(stringResource(current.label))
                }
            }
        },
        confirmButton = {
            if (status is SpeedTestStatus.Running) {
                TextButton(onClick = controller::cancel) { Text(stringResource(R.string.cancel)) }
            } else {
                TextButton(onClick = controller::start) {
                    Text(stringResource(if (status == SpeedTestStatus.Ready) R.string.speed_test_start else R.string.speed_test_retry))
                }
            }
        },
        dismissButton = {
            if (status !is SpeedTestStatus.Running) {
                TextButton(onClick = close) { Text(stringResource(R.string.speed_test_close)) }
            }
        },
    )
}

@Composable
private fun SpeedTestResults(downloadMbps: Double?, uploadMbps: Double?, latencyMs: Double?, jitterMs: Double?) {
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 } }
    if (downloadMbps != null) Text(stringResource(R.string.speed_test_download_result, format.format(downloadMbps)))
    if (uploadMbps != null) Text(stringResource(R.string.speed_test_upload_result, format.format(uploadMbps)))
    if (latencyMs != null) Text(stringResource(R.string.speed_test_latency_result, format.format(latencyMs)))
    if (jitterMs != null) Text(stringResource(R.string.speed_test_jitter_result, format.format(jitterMs)))
}
