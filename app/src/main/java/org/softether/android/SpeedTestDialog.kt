package org.softether.android

import android.net.ConnectivityManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import org.softether.android.speedtest.SpeedTestProgress
import org.softether.android.speedtest.SpeedTestStage
import org.softether.android.speedtest.SpeedTestStatus

@Composable
internal fun SpeedTestAction(handedness: Handedness) {
    var showDialog by remember { mutableStateOf(false) }
    TextButton(onClick = { showDialog = true }) { Text(stringResource(R.string.speed_test)) }
    if (showDialog) SpeedTestDialog(handedness, onDismiss = { showDialog = false })
}

@Composable
private fun SpeedTestDialog(handedness: Handedness, onDismiss: () -> Unit) {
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
                        SpeedTestResults(current.progress)
                    }
                    is SpeedTestStatus.Finished -> {
                        SpeedTestResults(current.result)
                        if (current.result.downloadMbps == null || current.result.uploadMbps == null) {
                            Text(stringResource(R.string.speed_test_failed))
                        }
                    }
                    is SpeedTestStatus.Message -> Text(stringResource(current.label))
                }
            }
        },
        confirmButton = {
            HandedActions(handedness) {
                if (status is SpeedTestStatus.Running) {
                    TextButton(onClick = controller::cancel) { Text(stringResource(R.string.cancel)) }
                } else {
                    TextButton(onClick = close) { Text(stringResource(R.string.speed_test_close)) }
                    TextButton(onClick = controller::start) {
                        Text(stringResource(if (status == SpeedTestStatus.Ready) R.string.speed_test_start else R.string.speed_test_retry))
                    }
                }
            }
        },
    )
}

@Composable
private fun SpeedTestResults(progress: SpeedTestProgress) {
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 } }
    with(progress) {
        RatePanel(stringResource(R.string.speed_test_download_result, downloadMbps?.let(format::format) ?: "—"),
            downloadHistory, MaterialTheme.colorScheme.primary)
        RatePanel(stringResource(R.string.speed_test_upload_result, uploadMbps?.let(format::format) ?: "—"),
            uploadHistory, MaterialTheme.colorScheme.tertiary)
        latencyMs?.let { Text(stringResource(R.string.speed_test_latency_result, format.format(it))) }
        jitterMs?.let { Text(stringResource(R.string.speed_test_jitter_result, format.format(it))) }
    }
}

@Composable
private fun RatePanel(label: String, samples: List<Double>, color: Color) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, style = MaterialTheme.typography.titleLarge)
            Canvas(Modifier.fillMaxWidth().height(40.dp)) {
                val inset = 2.dp.toPx()
                val height = size.height - 2 * inset
                for (line in 0..2) {
                    val y = inset + height * line / 2
                    drawLine(color.copy(alpha = 0.14f), Offset(0f, y), Offset(size.width, y))
                }
                val peak = samples.maxOrNull() ?: return@Canvas
                fun point(index: Int) = Offset(
                    inset + (size.width - 2 * inset) * index / (samples.size - 1).coerceAtLeast(1),
                    inset + height * (1 - samples[index] / peak.coerceAtLeast(0.001)).toFloat(),
                )
                for (index in 1 until samples.size) {
                    drawLine(color, point(index - 1), point(index), 2.dp.toPx(), StrokeCap.Round)
                }
                drawCircle(color, inset, point(samples.lastIndex))
            }
        }
    }
}
