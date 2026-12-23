package org.softether.android

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.softether.android.directory.Relay
import org.softether.android.directory.RelayLatency
import org.softether.android.update.UpdateModel
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private val model: BrowserModel by viewModels()
    private val autoConnect: AutoConnectModel by viewModels()
    private val appearance: AppearanceModel by viewModels()
    private val updates: UpdateModel by viewModels()
    private var pending: Intent? = null
    private var pendingAutoConnect = false
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val intent = pending
        val startAuto = pendingAutoConnect
        pending = null
        pendingAutoConnect = false
        if (result.resultCode == RESULT_OK) {
            if (intent != null) startTunnel(intent)
            else if (startAuto) startAutoConnect()
        }
    }
    private val killSwitchConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) openVpnSettings()
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.localized(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        pending = savedInstanceState?.getParcelable("pending")
        pendingAutoConnect = savedInstanceState?.getBoolean("pendingAutoConnect") == true
        setContent {
            val dark = isSystemInDarkTheme()
            val colors = when {
                Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(this)
                Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(this)
                dark -> darkColorScheme(primary = Color(0xff9fcaff))
                else -> lightColorScheme(primary = Color(0xff174b83))
            }
            MaterialTheme(colorScheme = colors) {
                val update by updates.state.collectAsStateWithLifecycle()
                val savedHand by appearance.handedness.collectAsStateWithLifecycle()
                val handedness = savedHand ?: Handedness.RIGHT
                var page by rememberSaveable { mutableStateOf(AppPage.HOME) }
                val savedPages = rememberSaveableStateHolder()
                val backToHome = { page = AppPage.HOME }
                val backToRelays = { page = AppPage.RELAYS }
                BackHandler(enabled = page != AppPage.HOME) {
                    page = when (page) {
                        AppPage.HOME, AppPage.RELAYS -> AppPage.HOME
                        AppPage.CONFIG, AppPage.ABOUT -> AppPage.RELAYS
                    }
                }
                when (page) {
                    AppPage.HOME -> SimpleHome(
                        model = model,
                        autoConnect = autoConnect,
                        handedness = handedness,
                        startAutoConnect = ::requestAutoConnect,
                        disconnect = { startService(VpnEngine.stopIntent(this)) },
                        resume = { startActivity(VpnShortcutActivity.resumeIntent(this)) },
                        openAdvanced = { page = AppPage.RELAYS },
                    )
                    AppPage.RELAYS -> savedPages.SaveableStateProvider(AppPage.RELAYS.name) {
                        Browser(
                            model = model,
                            handedness = handedness,
                            connect = ::requestTunnel,
                            disconnect = { startService(VpnEngine.stopIntent(this)) },
                            pause = { startService(VpnEngine.pauseIntent(this)) },
                            resume = { startActivity(VpnShortcutActivity.resumeIntent(this)) },
                            report = ::reportBug,
                            navigate = { page = it },
                            back = backToHome,
                        )
                    }
                    AppPage.CONFIG -> Config(handedness, backToRelays)
                    AppPage.ABOUT -> AboutPage(handedness, updates.supported, update, updates::check, updates::showPrompt, backToRelays)
                }
                if (savedHand == null) {
                    HandednessPrompt(appearance::chooseHandedness)
                } else if (update.showPrompt) {
                    UpdatePrompt(handedness, update, ::openUpdateLink, updates::dismissPrompt)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ReleaseAnalysisGuard.check()
    }

    private fun openUpdateLink() {
        val url = updates.state.value.release?.url ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
            updates.dismissPrompt()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.update_open_unavailable, Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, R.string.update_open_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    @Composable
    private fun Config(handedness: Handedness, back: () -> Unit) {
        var killSwitchEnabled by remember { mutableStateOf<Boolean?>(null) }
        LifecycleResumeEffect(Unit) {
            killSwitchEnabled = null
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    killSwitchEnabled = runCatching {
                        (service as? VpnEngine.KillSwitchStatusBinder)?.isEnabled()
                    }.getOrNull()
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    killSwitchEnabled = null
                }
            }
            bindService(VpnEngine.killSwitchStatusIntent(this@MainActivity), connection, Context.BIND_AUTO_CREATE)
            onPauseOrDispose { unbindService(connection) }
        }
        ConfigPage(
            selected = AppLanguage.selected(this),
            handedness = handedness,
            killSwitchEnabled = killSwitchEnabled,
            chooseLanguage = { choice ->
                if (choice != AppLanguage.selected(this)) {
                    choice.save(this)
                    VpnWidget.refresh(this)
                    recreate()
                }
            },
            chooseHandedness = appearance::chooseHandedness,
            configureKillSwitch = ::configureKillSwitch,
            back = back,
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelable("pending", pending)
        outState.putBoolean("pendingAutoConnect", pendingAutoConnect)
        super.onSaveInstanceState(outState)
    }

    private fun requestTunnel(relay: Relay, transport: Transport) {
        if (pending != null || pendingAutoConnect) return
        autoConnect.onManualConnect()
        val intent = VpnEngine.connectIntent(this, relay, transport)
        val prompt = VpnService.prepare(this)
        if (prompt == null) {
            startTunnel(intent)
        } else {
            pending = intent
            consent.launch(prompt)
        }
    }

    private fun requestAutoConnect() {
        if (pending != null || pendingAutoConnect) return
        val prompt = VpnService.prepare(this)
        if (prompt == null) {
            startAutoConnect()
        } else {
            pendingAutoConnect = true
            consent.launch(prompt)
        }
    }

    private fun startAutoConnect() {
        maybeRequestNotificationPermission()
        autoConnect.start(
            currentRelays = { model.browser.value.snapshot?.relays.orEmpty() },
            awaitRelays = model::awaitRelays,
        )
    }

    private fun configureKillSwitch() {
        val prompt = VpnService.prepare(this)
        if (prompt == null) openVpnSettings() else killSwitchConsent.launch(prompt)
    }

    private fun openVpnSettings() {
        try {
            startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.vpn_settings_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun startTunnel(intent: Intent) {
        startForegroundService(intent)
        maybeRequestNotificationPermission()
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            val prefs = getSharedPreferences("vpn", MODE_PRIVATE)
            if (!prefs.getBoolean("notification_prompt", false)) {
                prefs.edit().putBoolean("notification_prompt", true).apply()
                notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun reportBug() {
        val issues = Uri.parse("https://github.com/somedeveloper00/softether_android/issues")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, issues).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.github_issues_unavailable, Toast.LENGTH_LONG).show()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Browser(
    model: BrowserModel,
    handedness: Handedness,
    connect: (Relay, Transport) -> Unit,
    disconnect: () -> Unit,
    pause: () -> Unit,
    resume: () -> Unit,
    report: () -> Unit,
    navigate: (AppPage) -> Unit,
    back: () -> Unit,
) {
    val browser by model.browser.collectAsStateWithLifecycle()
    val relays by model.relays.collectAsStateWithLifecycle()
    val query by model.query.collectAsStateWithLifecycle()
    val sort by model.sort.collectAsStateWithLifecycle()
    val latency by model.latency.collectAsStateWithLifecycle()
    val pinging by model.pinging.collectAsStateWithLifecycle()
    val probeProgress by model.probeProgress.collectAsStateWithLifecycle()
    val session by VpnEngine.state.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    val accent = MaterialTheme.colorScheme.primary
    val locale = LocalConfiguration.current.locales[0]
    LaunchedEffect(locale) { model.displayLocale.value = locale }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, model, sort, browser.refreshing, browser.snapshot?.source) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (sort.responsiveOnly && !browser.refreshing) model.findResponsiveRelays(sort)
        }
    }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Relay?>(null) }

    Scaffold(topBar = { TopAppBar(title = { Text("VPN Gate", maxLines = 1) }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(value = query, onValueChange = { model.query.value = it },
                label = { Text(stringResource(R.string.search_relays)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            val source = browser.snapshot?.source
            val mirror = source?.source?.takeUnless { it == "https://www.vpngate.net/en/" || model.isBuiltInMirror(it) }
            if (source != null) {
                val time = remember(source.fetchedAt, locale) {
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(source.fetchedAt))
                }
                val host = mirror?.let { Uri.parse(it).encodedAuthority }
                Text(if (host == null) stringResource(R.string.directory_updated, time)
                    else stringResource(R.string.mirror_updated, host, time),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp))
            }
            if (browser.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (browser.failed) {
                Text(stringResource(if (source == null) R.string.directory_unavailable else R.string.directory_cached),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            }
            HorizontalDivider()
            if (sort.responsiveOnly && !browser.refreshing && source != null) {
                val progress = probeProgress
                if (progress != null || relays.isEmpty()) {
                    val label = when {
                        progress != null -> stringResource(
                            if (sort == Sort.TCP) R.string.tcp_checking else R.string.udp_checking,
                            progress.first, progress.second,
                        )
                        query.isNotBlank() -> stringResource(R.string.search_empty)
                        else -> stringResource(if (sort == Sort.TCP) R.string.tcp_empty else R.string.udp_empty)
                    }
                    Text(label, Modifier.padding(16.dp))
                }
            } else if (relays.isEmpty() && source != null && query.isNotBlank()) {
                Text(stringResource(R.string.search_empty), Modifier.padding(16.dp))
            }
            LazyColumn(Modifier.weight(1f).drawWithContent {
                drawContent()
                val layout = list.layoutInfo
                val visible = layout.visibleItemsInfo.size
                val total = layout.totalItemsCount
                if (visible in 1 until total && size.height > 0) {
                    val width = 3.dp.toPx()
                    val height = (size.height * visible / total).coerceIn(minOf(24.dp.toPx(), size.height), size.height)
                    val fraction = if (!list.canScrollForward) 1f
                        else (list.firstVisibleItemIndex.toFloat() / (total - visible)).coerceIn(0f, 1f)
                    val edge = 2.dp.toPx()
                    val x = if (layoutDirection == LayoutDirection.Rtl) edge else size.width - width - edge
                    drawRoundRect(accent, Offset(x, (size.height - height) * fraction),
                        Size(width, height), CornerRadius(width / 2))
                }
            }, state = list) {
                items(relays, key = { it.ip }) { relay ->
                    RelayRow(
                        relay = relay,
                        latency = latency[relay.ip],
                        pinging = relay.ip in pinging,
                        sort = sort,
                        onClick = { selected = relay },
                        onPing = { model.ping(relay) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            BuildFooter()
            SessionStrip(handedness, session, disconnect, pause, resume)
            HorizontalDivider()
            HandedActions(handedness, Modifier.padding(horizontal = 8.dp)) {
                TextButton(onClick = back) { Text(stringResource(R.string.back)) }
                Box {
                    TextButton(onClick = { sortMenu = true }) { Text(stringResource(R.string.sort)) }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        Sort.entries.forEach { option ->
                            DropdownMenuItem(text = {
                                val label = stringResource(option.title)
                                Text(if (option == sort) stringResource(R.string.sort_selected, label) else label)
                            }, onClick = { model.sortBy(option); sortMenu = false })
                        }
                    }
                }
                TextButton(onClick = model::refresh, enabled = !browser.refreshing) {
                    Text(stringResource(if (browser.failed) R.string.retry else R.string.refresh))
                }
                Box {
                    TextButton(onClick = { moreMenu = true }) { Text(stringResource(R.string.more)) }
                    DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.config)) }, onClick = {
                            moreMenu = false
                            navigate(AppPage.CONFIG)
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.about)) }, onClick = {
                            moreMenu = false
                            navigate(AppPage.ABOUT)
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.report_bug)) }, onClick = {
                            moreMenu = false
                            report()
                        })
                    }
                }
            }
        }
    }

    selected?.let { relay ->
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(countryLabel(relay), style = MaterialTheme.typography.titleLarge)
                Text(relay.host.ifBlank { relay.ip })
                if (relay.host.isNotBlank()) Text(relay.ip, style = MaterialTheme.typography.bodySmall)
                if (relay.logging.isNotBlank()) Text(stringResource(R.string.relay_logging, relay.logging))
                HandedActions(handedness) {
                    if (relay.tcp != null) {
                        TextButton(onClick = {
                            selected = null
                            connect(relay, Transport.TCP)
                        }) { Text(stringResource(R.string.connect_tcp)) }
                    }
                    if (relay.udp) {
                        TextButton(onClick = {
                            selected = null
                            connect(relay, Transport.UDP)
                        }) { Text(stringResource(R.string.connect_udp)) }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun BuildFooter() {
    val commit = when {
        BuildConfig.GIT_COMMIT.isEmpty() -> stringResource(R.string.build_commit_unknown)
        BuildConfig.GIT_DIRTY -> stringResource(R.string.build_commit_with_local_changes, BuildConfig.GIT_COMMIT)
        else -> BuildConfig.GIT_COMMIT
    }
    Text(
        text = stringResource(
            R.string.build_details,
            BuildConfig.VERSION_NAME,
            stringResource(if (BuildConfig.DEBUG) R.string.build_dev else R.string.build_release),
            commit,
        ),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SessionStrip(
    handedness: Handedness,
    state: TunnelState,
    disconnect: () -> Unit,
    pause: () -> Unit,
    resume: () -> Unit,
) {
    if (!state.active && state.error == null) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.small) {
        val status = state.error?.let { tunnelErrorLabel(it) } ?: stringResource(
            R.string.session_status, stringResource(state.phase.labelRes),
            stringResource(R.string.relay_transport, state.server, state.transport.toString()),
        )
        Column(Modifier.padding(top = 8.dp)) {
            Text(status, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium)
            if (state.active && state.phase != TunnelPhase.DISCONNECTING) {
                HandedActions(handedness, Modifier.padding(horizontal = 4.dp)) {
                    if (state.phase == TunnelPhase.CONNECTED) {
                        SpeedTestAction(handedness)
                        TextButton(onClick = pause) { Text(stringResource(R.string.pause_vpn)) }
                    } else if (state.phase == TunnelPhase.PAUSED) {
                        TextButton(onClick = resume) { Text(stringResource(R.string.resume_vpn)) }
                    }
                    TextButton(onClick = disconnect) {
                        val label = when (state.phase) {
                            TunnelPhase.CONNECTED, TunnelPhase.PAUSED, TunnelPhase.PAUSING -> R.string.disconnect
                            else -> R.string.cancel
                        }
                        Text(stringResource(label))
                    }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun RelayRow(
    relay: Relay,
    latency: RelayLatency?,
    pinging: Boolean,
    sort: Sort,
    onClick: () -> Unit,
    onPing: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(countryLabel(relay), style = MaterialTheme.typography.titleMedium)
        Text(relay.host.ifBlank { relay.ip }, style = MaterialTheme.typography.bodyMedium)
        val details = listOfNotNull(
            relay.speed?.let { stringResource(R.string.throughput, it / 1_000_000.0) },
            latency?.let {
                latencyLabel("TCP", it.tcp, true).takeIf { relay.tcp != null && sort != Sort.UDP }
            },
            latency?.let {
                latencyLabel("UDP", it.udp, true).takeIf { relay.udp && sort != Sort.TCP }
            },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(details.joinToString("  ·  "), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary)
            TextButton(onClick = onPing, enabled = !pinging) {
                Text(stringResource(if (pinging) R.string.pinging else R.string.ping))
            }
        }
    }
}

@Composable
private fun latencyLabel(transport: String, milliseconds: Long?, sampled: Boolean) = when {
    milliseconds != null -> stringResource(R.string.latency_value, transport, milliseconds)
    sampled -> stringResource(R.string.latency_no_reply, transport)
    else -> stringResource(R.string.latency_pending, transport)
}

@Composable
internal fun countryLabel(relay: Relay): String {
    val name = relay.displayCountry(LocalConfiguration.current.locales[0])
        .ifBlank { stringResource(R.string.unknown_country) }
    val code = relay.flagCode() ?: return name
    val flag = buildString { code.forEach { appendCodePoint(0x1F1E6 + (it - 'A')) } }
    return "$flag $name"
}
