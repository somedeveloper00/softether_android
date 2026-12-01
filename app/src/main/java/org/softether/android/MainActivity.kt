package org.softether.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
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
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import org.softether.android.directory.Relay
import org.softether.android.directory.RelayLatency
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val model: BrowserModel by viewModels()
    private var pending: Intent? = null
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val intent = pending
        pending = null
        if (result.resultCode == RESULT_OK && intent != null) startTunnel(intent)
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        pending = savedInstanceState?.getParcelable("pending")
        setContent {
            val dark = isSystemInDarkTheme()
            val colors = when {
                Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(this)
                Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(this)
                dark -> darkColorScheme(primary = Color(0xff9fcaff))
                else -> lightColorScheme(primary = Color(0xff174b83))
            }
            MaterialTheme(colorScheme = colors) {
                Browser(model, ::requestTunnel, { startService(VpnEngine.stopIntent(this)) }, ::reportBug)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelable("pending", pending)
        super.onSaveInstanceState(outState)
    }

    private fun requestTunnel(relay: Relay, transport: Transport) {
        if (pending != null) return
        val intent = VpnEngine.connectIntent(this, relay, transport)
        val prompt = VpnService.prepare(this)
        if (prompt == null) {
            startTunnel(intent)
        } else {
            pending = intent
            consent.launch(prompt)
        }
    }

    private fun startTunnel(intent: Intent) {
        startForegroundService(intent)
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

    private fun reportBug(): Boolean {
        val uri = Uri.parse("mailto:$REPORT_ADDRESS?subject=${Uri.encode("SoftEther VPN Gate bug report")}" +
            "&body=${Uri.encode(reportBody())}")
        return try {
            startActivity(Intent(Intent.ACTION_SENDTO, uri))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}

private const val REPORT_ADDRESS = "barari.saeed.am@gmail.com"
private fun reportBody() = "App version ${BuildConfig.VERSION_NAME}\nAndroid ${Build.VERSION.RELEASE}\n\n" +
    "What happened?\n\nSteps to reproduce\n\nWhat did you expect?\n"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Browser(
    model: BrowserModel,
    connect: (Relay, Transport) -> Unit,
    disconnect: () -> Unit,
    report: () -> Boolean,
) {
    val browser by model.browser.collectAsStateWithLifecycle()
    val relays by model.relays.collectAsStateWithLifecycle()
    val query by model.query.collectAsStateWithLifecycle()
    val sort by model.sort.collectAsStateWithLifecycle()
    val latency by model.latency.collectAsStateWithLifecycle()
    val session by VpnEngine.state.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    val accent = MaterialTheme.colorScheme.primary
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentRelays by rememberUpdatedState(relays)
    LaunchedEffect(lifecycle, model, list) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            model.measureVisible(snapshotFlow {
                list.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                    currentRelays.getOrNull(item.index)?.takeIf { it.ip == item.key }
                }
            })
        }
    }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var reportFallback by remember { mutableStateOf(false) }
    var mirrorDialog by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Relay?>(null) }

    Scaffold(topBar = {
        TopAppBar(title = { Text("VPN Gate", maxLines = 1) }, actions = {
            Box {
                TextButton(onClick = { sortMenu = true }) { Text("Sort") }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    Sort.entries.forEach { option ->
                        DropdownMenuItem(text = { Text(if (option == sort) "✓  ${option.title}" else option.title) },
                            onClick = { model.sortBy(option); sortMenu = false })
                    }
                }
            }
            TextButton(onClick = model::refresh, enabled = !browser.refreshing) { Text("Refresh") }
            Box {
                TextButton(onClick = { moreMenu = true }) { Text("More") }
                DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                    DropdownMenuItem(text = { Text("Add mirror") }, onClick = {
                        moreMenu = false
                        mirrorDialog = true
                    })
                    DropdownMenuItem(text = { Text("Report a bug") }, onClick = {
                        moreMenu = false
                        reportFallback = !report()
                    })
                }
            }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(value = query, onValueChange = { model.query.value = it },
                label = { Text("Search country, hostname or IP") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            SessionStrip(session, disconnect)
            val source = browser.snapshot?.source
            val mirror = source?.source?.takeUnless { it == "https://www.vpngate.net/en/" }
            if (source != null) {
                val time = remember(source.fetchedAt) {
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(source.fetchedAt))
                }
                val host = mirror?.let { Uri.parse(it).encodedAuthority }
                Text(if (host == null) "Updated $time" else "Mirror $host · Updated $time",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp))
            }
            if (browser.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (browser.failed) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(if (source == null) "VPN Gate is unavailable." else "Refresh failed. Showing saved servers.",
                        Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = model::refresh) { Text("Retry") }
                }
            }
            HorizontalDivider()
            if (relays.isEmpty() && source != null && query.isNotBlank()) {
                Text("No servers match your search.", Modifier.padding(16.dp))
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
                    drawRoundRect(accent, Offset(size.width - width - 2.dp.toPx(), (size.height - height) * fraction),
                        Size(width, height), CornerRadius(width / 2))
                }
            }, state = list) {
                items(relays, key = { it.ip }) { relay ->
                    RelayRow(relay, latency[relay.ip], onClick = { selected = relay })
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            BuildFooter()
        }
    }

    selected?.let { relay ->
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(countryLabel(relay), style = MaterialTheme.typography.titleLarge)
                Text(relay.host.ifBlank { relay.ip })
                if (relay.host.isNotBlank()) Text(relay.ip, style = MaterialTheme.typography.bodySmall)
                if (relay.logging.isNotBlank()) Text("Relay logging · ${relay.logging}")
                if (relay.tcp != null) {
                    TextButton(onClick = {
                        selected = null
                        connect(relay, Transport.TCP)
                    }) { Text("Connect via TCP") }
                }
                if (relay.udp) {
                    TextButton(onClick = {
                        selected = null
                        connect(relay, Transport.UDP)
                    }) { Text("Connect via UDP") }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
    if (mirrorDialog) {
        var input by remember { mutableStateOf("") }
        var invalid by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { mirrorDialog = false },
            title = { Text("Add fallback mirror") },
            text = {
                OutlinedTextField(value = input, onValueChange = { input = it; invalid = false },
                    singleLine = true, label = { Text("Mirror address") },
                    supportingText = { Text(if (invalid) "Enter a public IP mirror URL."
                        else "Enter the mirror IP and port from VPN Gate.") },
                    isError = invalid)
            },
            confirmButton = { TextButton(enabled = input.isNotBlank(), onClick = {
                if (model.addMirror(input)) mirrorDialog = false else invalid = true
            }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { mirrorDialog = false }) { Text("Cancel") } })
    }
    if (reportFallback) {
        val clipboard = LocalClipboardManager.current
        AlertDialog(onDismissRequest = { reportFallback = false },
            title = { Text("Report a bug") },
            text = { Text("No email app is available. Copy the address and report template.") },
            confirmButton = { TextButton(onClick = {
                clipboard.setText(AnnotatedString("$REPORT_ADDRESS\n\n${reportBody()}"))
                reportFallback = false
            }) { Text("Copy") } },
            dismissButton = { TextButton(onClick = { reportFallback = false }) { Text("Close") } })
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
private fun SessionStrip(state: TunnelState, disconnect: () -> Unit) {
    if (!state.active && state.error == null) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.small) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(state.error ?: "${state.phase.title} · ${state.server} · ${state.transport}",
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (state.active) {
                TextButton(onClick = disconnect) {
                    Text(if (state.phase == TunnelPhase.CONNECTED) "Disconnect" else "Cancel")
                }
            }
        }
    }
}

@Composable
private fun RelayRow(relay: Relay, latency: RelayLatency?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(countryLabel(relay), style = MaterialTheme.typography.titleMedium)
        Text(relay.host.ifBlank { relay.ip }, style = MaterialTheme.typography.bodyMedium)
        val details = listOfNotNull(
            relay.speed?.let { String.format(Locale.getDefault(), "%.1f Mbps", it / 1_000_000.0) },
            latencyLabel("TCP", latency?.tcp, latency != null).takeIf { relay.tcp != null },
            latencyLabel("UDP", latency?.udp, latency != null).takeIf { relay.udp },
        )
        Text(details.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary)
    }
}

private fun latencyLabel(transport: String, milliseconds: Long?, sampled: Boolean) =
    "$transport ${milliseconds?.let { "$it ms" } ?: if (sampled) "No reply" else "…"}"

private val countryCodesByName by lazy {
    Locale.getISOCountries().associateBy { Locale("", it).getDisplayCountry(Locale.ENGLISH) } +
        mapOf("Korea Republic of" to "KR", "Russian Federation" to "RU", "Viet Nam" to "VN",
            "Iran (ISLAMIC Republic Of)" to "IR", "Taiwan" to "TW")
}

private fun countryLabel(relay: Relay): String {
    val name = relay.country.ifBlank { "Unknown country" }
    val code = relay.countryCode ?: countryCodesByName[name]
    if (code == null || code.length != 2 || code.any { it !in 'A'..'Z' }) return name
    val flag = buildString { code.forEach { appendCodePoint(0x1F1E6 + (it - 'A')) } }
    return "$flag $name"
}
