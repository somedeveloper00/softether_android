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
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.softether.android.directory.Relay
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
            val colors = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xff9fcaff))
                else lightColorScheme(primary = Color(0xff174b83))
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
        if (pending != null || VpnEngine.state.value.active) return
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
    val session by VpnEngine.state.collectAsStateWithLifecycle()
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var reportFallback by remember { mutableStateOf(false) }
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
            LazyColumn(Modifier.weight(1f)) {
                items(relays, key = { it.ip }) { relay ->
                    RelayRow(relay, onClick = { selected = relay })
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }

    selected?.let { relay ->
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(relay.country, style = MaterialTheme.typography.titleLarge)
                Text(relay.host.ifBlank { relay.ip })
                if (relay.host.isNotBlank()) Text(relay.ip, style = MaterialTheme.typography.bodySmall)
                if (relay.logging.isNotBlank()) Text("Relay logging · ${relay.logging}")
                if (session.active) Text("End the current VPN session to switch servers.")
                if (relay.tcp != null) {
                    TextButton(enabled = !session.active, onClick = {
                        selected = null
                        connect(relay, Transport.TCP)
                    }) { Text("Connect via TCP") }
                }
                if (relay.udp) {
                    TextButton(enabled = !session.active, onClick = {
                        selected = null
                        connect(relay, Transport.UDP)
                    }) { Text("Connect via UDP") }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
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
private fun SessionStrip(state: TunnelState, disconnect: () -> Unit) {
    if (!state.active && state.error == null) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.small) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val phase = when {
                state.stopping -> "Disconnecting"
                state.connected -> "Connected"
                else -> "Connecting"
            }
            Text(state.error ?: "$phase · ${state.server} · ${state.transport}",
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (state.active) {
                TextButton(onClick = disconnect, enabled = !state.stopping) {
                    Text(if (state.connected) "Disconnect" else "Cancel")
                }
            }
        }
    }
}

@Composable
private fun RelayRow(relay: Relay, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(relay.country.ifBlank { "Unknown country" }, style = MaterialTheme.typography.titleMedium)
        Text(relay.host.ifBlank { relay.ip }, style = MaterialTheme.typography.bodyMedium)
        val details = listOfNotNull(
            relay.ping?.let { "$it ms" },
            relay.speed?.let { String.format(Locale.getDefault(), "%.1f Mbps", it / 1_000_000.0) },
            "TCP".takeIf { relay.tcp != null },
            "UDP".takeIf { relay.udp },
        )
        Text(details.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
