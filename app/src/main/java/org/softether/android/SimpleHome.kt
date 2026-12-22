package org.softether.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.softether.android.directory.Relay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SimpleHome(
    model: BrowserModel,
    autoConnect: AutoConnectModel,
    handedness: Handedness,
    startAutoConnect: () -> Unit,
    disconnect: () -> Unit,
    resume: () -> Unit,
    openAdvanced: () -> Unit,
) {
    val browser by model.browser.collectAsStateWithLifecycle()
    val auto by autoConnect.state.collectAsStateWithLifecycle()
    val session by VpnEngine.state.collectAsStateWithLifecycle()

    val relays = browser.snapshot?.relays.orEmpty()
    val eligibleCount = remember(relays) {
        relays.count { AutoConnectPlanner.preferredTransport(it) != null }
    }
    val activeRelay = remember(auto.candidate, auto.connectedRelay, session.serverIp, session.server, relays) {
        when {
            auto.running -> auto.candidate?.relay
            session.active -> {
                auto.connectedRelay?.takeIf {
                    (session.serverIp.isNotBlank() && it.ip == session.serverIp) ||
                        (session.server.isNotBlank() && (it.host == session.server || it.ip == session.server))
                } ?: relays.firstOrNull {
                    (session.serverIp.isNotBlank() && it.ip == session.serverIp) ||
                        (session.server.isNotBlank() && (it.host == session.server || it.ip == session.server))
                }
            }
            else -> null
        }
    }
    val activeTransport = if (auto.running) auto.candidate?.transport else session.transport

    Scaffold(
        topBar = { TopAppBar(title = { Text("VPN Gate", maxLines = 1) }) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Spacer(Modifier.height(12.dp))
                StatusHero(
                    auto = auto,
                    session = session,
                    browser = browser,
                    eligibleCount = eligibleCount,
                )

                if (auto.stage == AutoConnectStage.CONNECTING || session.active) {
                    ActiveServerCard(
                        relay = activeRelay,
                        fallbackServer = session.server,
                        fallbackIp = session.serverIp,
                        transport = activeTransport,
                    )
                }

                val currentCandidate = auto.candidate
                if (auto.stage == AutoConnectStage.CONNECTING && currentCandidate != null) {
                    AutoConnectProgressCard(auto = auto, candidate = currentCandidate)
                }

                if (!auto.running && !session.active) {
                    val failureText = auto.failure?.let { autoConnectFailureLabel(it) }
                        ?: session.error?.let { tunnelErrorLabel(it) }
                    if (failureText != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = failureText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                if (auto.skippedCountries.isNotEmpty()) {
                                    Text(
                                        text = stringResource(
                                            R.string.auto_connect_skipped_countries,
                                            skippedCountriesText(auto.skippedCountries),
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            BottomHandedControls(
                handedness = handedness,
                auto = auto,
                session = session,
                startAutoConnect = startAutoConnect,
                cancelAutoConnect = autoConnect::cancel,
                skipCountry = autoConnect::skipCurrentCountry,
                disconnect = disconnect,
                resume = resume,
                openAdvanced = openAdvanced,
            )
        }
    }
}

@Composable
private fun StatusHero(
    auto: AutoConnectState,
    session: TunnelState,
    browser: BrowserState,
    eligibleCount: Int,
) {
    val isConnected = !auto.running && session.active && session.phase == TunnelPhase.CONNECTED
    val isPaused = !auto.running && session.active && session.phase == TunnelPhase.PAUSED
    val isBusy = auto.running || (session.active && !isConnected && !isPaused)
    val isFailed = !auto.running && !session.active && (auto.failure != null || session.error != null)

    val candidate = auto.candidate
    val countdownProgress = if (auto.stage == AutoConnectStage.CONNECTING &&
        candidate?.timeoutMs != null &&
        !auto.switching &&
        !auto.waitingForNetwork
    ) {
        ((auto.remainingTimeoutMs ?: candidate.timeoutMs).toFloat() / candidate.timeoutMs.toFloat()).coerceIn(0f, 1f)
    } else {
        null
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.size(96.dp),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isConnected -> {
                    val container = MaterialTheme.colorScheme.primaryContainer
                    val strokeColor = MaterialTheme.colorScheme.primary
                    Surface(shape = CircleShape, color = container, modifier = Modifier.fillMaxSize()) {
                        Canvas(Modifier.fillMaxSize().padding(26.dp)) {
                            val start = Offset(size.width * 0.12f, size.height * 0.54f)
                            val mid = Offset(size.width * 0.42f, size.height * 0.82f)
                            val end = Offset(size.width * 0.88f, size.height * 0.22f)
                            drawLine(strokeColor, start, mid, strokeWidth = 5.dp.toPx(), cap = StrokeCap.Round)
                            drawLine(strokeColor, mid, end, strokeWidth = 5.dp.toPx(), cap = StrokeCap.Round)
                        }
                    }
                }
                isBusy -> {
                    if (countdownProgress != null) {
                        CircularProgressIndicator(
                            progress = { countdownProgress },
                            modifier = Modifier.fillMaxSize(),
                            strokeWidth = 6.dp,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                        val secondsLeft = (((auto.remainingTimeoutMs ?: 0L) + 999L) / 1000L).coerceAtLeast(1L)
                        Text(
                            text = "${secondsLeft}s",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.fillMaxSize(),
                            strokeWidth = 6.dp,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                    }
                }
                isPaused -> {
                    val container = MaterialTheme.colorScheme.secondaryContainer
                    val barColor = MaterialTheme.colorScheme.onSecondaryContainer
                    Surface(shape = CircleShape, color = container, modifier = Modifier.fillMaxSize()) {
                        Canvas(Modifier.fillMaxSize().padding(30.dp)) {
                            val x1 = size.width * 0.30f
                            val x2 = size.width * 0.70f
                            drawLine(barColor, Offset(x1, size.height * 0.15f), Offset(x1, size.height * 0.85f),
                                strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round)
                            drawLine(barColor, Offset(x2, size.height * 0.15f), Offset(x2, size.height * 0.85f),
                                strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round)
                        }
                    }
                }
                else -> {
                    val container = if (isFailed) MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh
                    val ringColor = if (isFailed) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.outline
                    Surface(shape = CircleShape, color = container, modifier = Modifier.fillMaxSize()) {
                        Canvas(Modifier.fillMaxSize().padding(28.dp)) {
                            drawCircle(
                                color = ringColor,
                                radius = size.minDimension / 2f,
                                style = Stroke(width = 4.dp.toPx()),
                            )
                            drawLine(
                                color = ringColor,
                                start = Offset(size.width / 2f, size.height * 0.10f),
                                end = Offset(size.width / 2f, size.height * 0.48f),
                                strokeWidth = 4.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }
            }
        }

        val headline = when {
            auto.stage == AutoConnectStage.LOADING_SERVERS -> stringResource(R.string.auto_connect_loading_servers)
            auto.stage == AutoConnectStage.CONNECTING -> stringResource(R.string.auto_connect_connecting)
            session.active -> stringResource(session.phase.labelRes)
            else -> stringResource(R.string.shortcut_disconnected)
        }
        Text(
            text = headline,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )

        val subtitle = when {
            auto.stage == AutoConnectStage.CONNECTING -> when {
                auto.switching -> stringResource(R.string.auto_connect_switching)
                auto.waitingForNetwork -> stringResource(R.string.auto_connect_waiting_network_paused)
                session.active -> stringResource(session.phase.labelRes)
                else -> stringResource(R.string.phase_connecting)
            }
            auto.stage == AutoConnectStage.LOADING_SERVERS -> stringResource(R.string.auto_connect_updating_servers)
            session.active -> null
            browser.refreshing -> stringResource(R.string.auto_connect_updating_servers)
            eligibleCount > 0 -> stringResource(R.string.auto_connect_servers_ready, eligibleCount)
            browser.failed -> stringResource(R.string.directory_unavailable)
            else -> stringResource(R.string.auto_connect_ready)
        }
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (!auto.running && !session.active && browser.refreshing) {
            LinearProgressIndicator(Modifier.fillMaxWidth(0.55f))
        }
        if (!auto.running && !session.active && browser.failed && eligibleCount > 0) {
            Text(
                text = stringResource(R.string.directory_cached),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ActiveServerCard(
    relay: Relay?,
    fallbackServer: String,
    fallbackIp: String,
    transport: Transport?,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (relay != null) {
                Text(countryLabel(relay), style = MaterialTheme.typography.titleLarge)
                Text(
                    text = relay.host.ifBlank { relay.ip },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (relay.host.isNotBlank()) {
                    Text(
                        text = relay.ip,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val metrics = listOfNotNull(
                    transport?.name,
                    relay.speed?.let { stringResource(R.string.throughput, it / 1_000_000.0) },
                    relay.ping?.let { stringResource(R.string.auto_connect_ping, it) },
                )
                if (metrics.isNotEmpty()) {
                    Text(
                        text = metrics.joinToString("  ·  "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                Text(
                    text = fallbackServer.ifBlank { fallbackIp },
                    style = MaterialTheme.typography.titleMedium,
                )
                val metrics = listOfNotNull(
                    fallbackIp.takeIf { it.isNotBlank() && it != fallbackServer },
                    transport?.name,
                )
                if (metrics.isNotEmpty()) {
                    Text(
                        text = metrics.joinToString("  ·  "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoConnectProgressCard(
    auto: AutoConnectState,
    candidate: AutoConnectCandidate,
) {
    val orderLabel = stringResource(
        when (candidate.order) {
            AutoConnectOrder.SCORE -> R.string.auto_connect_order_score
            AutoConnectOrder.SPEED -> R.string.auto_connect_order_speed
        },
    )
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.auto_connect_attempt, candidate.attempt, orderLabel),
                style = MaterialTheme.typography.titleSmall,
            )

            val timeoutMs = candidate.timeoutMs
            when {
                auto.waitingForNetwork -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(
                        text = stringResource(R.string.auto_connect_waiting_network_paused),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                timeoutMs != null && !auto.switching -> {
                    val remaining = (auto.remainingTimeoutMs ?: timeoutMs).coerceIn(0L, timeoutMs)
                    val secondsLeft = ((remaining + 999L) / 1000L).coerceAtLeast(1L)
                    LinearProgressIndicator(
                        progress = { remaining.toFloat() / timeoutMs.toFloat() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(R.string.auto_connect_fast_timeout, secondsLeft),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    val elapsedSeconds = auto.elapsedAttemptMs / 1000L
                    Text(
                        text = stringResource(R.string.auto_connect_waiting_response, elapsedSeconds),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (auto.totalEligible > 0) {
                Text(
                    text = stringResource(R.string.auto_connect_tried_count, auto.triedCount, auto.totalEligible),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (auto.skippedCountries.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.auto_connect_skipped_countries,
                        skippedCountriesText(auto.skippedCountries),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            auto.lastError?.let { error ->
                Text(
                    text = stringResource(R.string.auto_connect_last_error, tunnelErrorLabel(error)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun BottomHandedControls(
    handedness: Handedness,
    auto: AutoConnectState,
    session: TunnelState,
    startAutoConnect: () -> Unit,
    cancelAutoConnect: () -> Unit,
    skipCountry: (String?) -> Unit,
    disconnect: () -> Unit,
    resume: () -> Unit,
    openAdvanced: () -> Unit,
) {
    val layoutDirection = LocalLayoutDirection.current
    val horizontalArrangement = when (handedness) {
        Handedness.LEFT -> Arrangement.Absolute.Left
        Handedness.RIGHT -> Arrangement.Absolute.Right
    }
    // Keep the primary thumb button physically closest to the preferred hand edge in both LTR and RTL.
    val primaryFirst = (handedness == Handedness.LEFT) xor (layoutDirection == LayoutDirection.Rtl)
    val currentCountryKey = auto.candidate?.relay?.let(AutoConnectPlanner::countryKey)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (auto.stage == AutoConnectStage.CONNECTING && currentCountryKey != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = horizontalArrangement,
            ) {
                FilledTonalButton(
                    onClick = { skipCountry(currentCountryKey) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Text(stringResource(R.string.skip_country))
                }
            }
        } else if (!auto.running && session.active && session.phase == TunnelPhase.PAUSED) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = horizontalArrangement,
            ) {
                FilledTonalButton(
                    onClick = disconnect,
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Text(stringResource(R.string.disconnect))
                }
            }
        }

        val primaryLabel: String
        val primaryEnabled: Boolean
        val primaryDestructive: Boolean
        val primaryAction: () -> Unit
        when {
            auto.running -> {
                primaryLabel = stringResource(R.string.cancel)
                primaryEnabled = true
                primaryDestructive = true
                primaryAction = cancelAutoConnect
            }
            session.active && session.phase == TunnelPhase.CONNECTED -> {
                primaryLabel = stringResource(R.string.disconnect)
                primaryEnabled = true
                primaryDestructive = true
                primaryAction = disconnect
            }
            session.active && session.phase == TunnelPhase.PAUSED -> {
                primaryLabel = stringResource(R.string.resume_vpn)
                primaryEnabled = true
                primaryDestructive = false
                primaryAction = resume
            }
            session.active && session.stopping -> {
                primaryLabel = stringResource(session.phase.labelRes)
                primaryEnabled = false
                primaryDestructive = false
                primaryAction = {}
            }
            session.active -> {
                primaryLabel = stringResource(R.string.cancel)
                primaryEnabled = true
                primaryDestructive = true
                primaryAction = disconnect
            }
            else -> {
                primaryLabel = stringResource(R.string.auto_connect)
                primaryEnabled = true
                primaryDestructive = false
                primaryAction = startAutoConnect
            }
        }

        val primaryColors = if (primaryDestructive) {
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            )
        } else {
            ButtonDefaults.buttonColors()
        }

        val primaryButton: @Composable () -> Unit = {
            Button(
                onClick = primaryAction,
                enabled = primaryEnabled,
                colors = primaryColors,
                modifier = Modifier.heightIn(min = 56.dp),
                contentPadding = PaddingValues(horizontal = 28.dp, vertical = 16.dp),
            ) {
                Text(primaryLabel, style = MaterialTheme.typography.titleMedium)
            }
        }
        val advancedButton: @Composable () -> Unit = {
            OutlinedButton(
                onClick = openAdvanced,
                modifier = Modifier.heightIn(min = 56.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            ) {
                Text(stringResource(R.string.advanced), style = MaterialTheme.typography.titleMedium)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = horizontalArrangement,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (primaryFirst) {
                primaryButton()
                Spacer(Modifier.width(12.dp))
                advancedButton()
            } else {
                advancedButton()
                Spacer(Modifier.width(12.dp))
                primaryButton()
            }
        }
    }
}

@Composable
private fun skippedCountriesText(skipped: List<SkippedCountry>): String =
    skipped.map { countryLabel(it.relay) }.joinToString(", ")

@Composable
private fun autoConnectFailureLabel(failure: AutoConnectFailure): String = when (failure) {
    AutoConnectFailure.NO_SERVERS -> stringResource(R.string.auto_connect_failed_no_servers)
    AutoConnectFailure.EXHAUSTED -> stringResource(R.string.auto_connect_failed_exhausted)
    AutoConnectFailure.ALL_COUNTRIES_SKIPPED -> stringResource(R.string.auto_connect_failed_all_skipped)
    AutoConnectFailure.PERMISSION_REVOKED -> stringResource(R.string.error_vpn_revoked)
    AutoConnectFailure.BACKGROUND_RESTRICTED -> stringResource(R.string.auto_connect_failed_background)
}
