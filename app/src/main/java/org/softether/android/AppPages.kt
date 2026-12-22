package org.softether.android

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.softether.android.update.UpdateState

internal enum class AppPage { HOME, RELAYS, CONFIG, ABOUT }

@Composable
internal fun ConfigPage(
    selected: AppLanguage,
    handedness: Handedness,
    killSwitchEnabled: Boolean?,
    chooseLanguage: (AppLanguage) -> Unit,
    chooseHandedness: (Handedness) -> Unit,
    configureKillSwitch: () -> Unit,
    back: () -> Unit,
) {
    AppPageLayout(R.string.config, handedness, back) {
        Text(stringResource(R.string.handedness), style = MaterialTheme.typography.titleMedium)
        Column(Modifier.selectableGroup()) {
            for (hand in Handedness.entries) {
                SettingOption(hand == handedness, { chooseHandedness(hand) }, stringResource(hand.title))
            }
        }
        HorizontalDivider()
        Text(stringResource(R.string.kill_switch), style = MaterialTheme.typography.titleMedium)
        val status = when (killSwitchEnabled) {
            true -> R.string.kill_switch_enabled
            false -> R.string.kill_switch_disabled
            null -> R.string.kill_switch_status_unavailable
        }
        Text(stringResource(status), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.kill_switch_description), style = MaterialTheme.typography.bodyMedium)
        HandedActions(handedness) {
            TextButton(onClick = configureKillSwitch) { Text(stringResource(R.string.open_vpn_settings)) }
        }
        HorizontalDivider()
        Text(stringResource(R.string.language), style = MaterialTheme.typography.titleMedium)
        Column(Modifier.selectableGroup()) {
            for (language in AppLanguage.entries) {
                SettingOption(language == selected, { chooseLanguage(language) },
                    if (language == AppLanguage.SYSTEM) stringResource(R.string.language_system) else language.selfName)
            }
        }
    }
}

@Composable
private fun SettingOption(selected: Boolean, onClick: () -> Unit, label: String) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label)
    }
}

private data class LibraryNotice(val name: String, @StringRes val role: Int, val license: String, val url: String)

private const val APACHE = "Apache License 2.0"
private const val ANDROIDX_LICENSE = "https://android.googlesource.com/platform/frameworks/support/+/androidx-main/LICENSE.txt"
private const val VPN_GATE_OVERVIEW = "https://www.vpngate.net/en/about_overview.aspx"
private val libraryNotices = listOf(
    LibraryNotice("Kotlin and Coroutines", R.string.about_kotlin, APACHE, "https://kotlinlang.org/docs/faq.html#is-kotlin-free"),
    LibraryNotice("Jetpack Compose / Material 3", R.string.about_compose, APACHE, ANDROIDX_LICENSE),
    LibraryNotice("AndroidX Activity, Lifecycle, Room", R.string.about_androidx, APACHE, ANDROIDX_LICENSE),
    LibraryNotice("SoftEther VPN", R.string.about_softether, APACHE, "https://github.com/SoftEtherVPN/SoftEtherVPN#license"),
    LibraryNotice("jsoup", R.string.about_jsoup, "MIT License", "https://jsoup.org/license"),
    LibraryNotice("XZ for Java", R.string.about_xz, "BSD Zero Clause License (0BSD)", "https://github.com/tukaani-project/xz-java/blob/v1.10/COPYING"),
)

private enum class BundledNotice(@StringRes val title: Int, val asset: String) {
    SOFTETHER(R.string.softether_notices, "softether-licenses/LICENSE"),
    THIRD_PARTY(R.string.third_party_notices, "softether-licenses/THIRD_PARTY.TXT"),
}

@Composable
internal fun AboutPage(
    handedness: Handedness,
    updatesSupported: Boolean,
    update: UpdateState,
    checkForUpdate: () -> Unit,
    showUpdate: () -> Unit,
    back: () -> Unit,
) {
    var notice by rememberSaveable { mutableStateOf<BundledNotice?>(null) }
    val selected = notice
    BackHandler(enabled = selected != null) { notice = null }
    if (selected != null) {
        val context = LocalContext.current
        var body by remember(context, selected) { mutableStateOf(context.getString(R.string.loading_notice)) }
        LaunchedEffect(context, selected) {
            body = withContext(Dispatchers.IO) {
                runCatching { context.assets.open(selected.asset).bufferedReader().use { it.readText() } }
                    .getOrElse { context.getString(R.string.notice_unavailable) }
            }
        }
        key(selected) {
            AppPageLayout(selected.title, handedness, { notice = null }) {
                Text(body, style = MaterialTheme.typography.bodySmall)
            }
        }
        return
    }

    val uriHandler = LocalUriHandler.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val linkUnavailable = stringResource(R.string.about_link_unavailable)
    fun openLink(url: String) {
        try {
            uriHandler.openUri(url)
        } catch (_: IllegalArgumentException) {
            scope.launch { snackbar.showSnackbar(linkUnavailable) }
        }
    }
    AppPageLayout(R.string.about, handedness, back, snackbar) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.update_installed_version, BuildConfig.VERSION_NAME))
        if (updatesSupported) {
            UpdateControls(handedness, update, checkForUpdate, showUpdate)
        }
        Text(stringResource(R.string.written_by), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.about_vpngate_credit), style = MaterialTheme.typography.bodyMedium)
        HandedActions(handedness) {
            TextButton(onClick = { openLink(VPN_GATE_OVERVIEW) }) { Text(stringResource(R.string.about_vpngate_website)) }
        }
        Text(stringResource(R.string.frameworks_and_licenses), style = MaterialTheme.typography.titleMedium)
        for (library in libraryNotices) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(library.name, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(library.role), style = MaterialTheme.typography.bodyMedium)
                HandedActions(handedness) {
                    TextButton(onClick = { openLink(library.url) }) { Text(library.license) }
                }
            }
            HorizontalDivider()
        }
        for (item in BundledNotice.entries) {
            HandedActions(handedness) {
                TextButton(onClick = { notice = item }) { Text(stringResource(item.title)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppPageLayout(
    @StringRes title: Int,
    handedness: Handedness,
    back: () -> Unit,
    snackbar: SnackbarHostState? = null,
    content: @Composable () -> Unit,
) {
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(title)) }) },
        snackbarHost = { if (snackbar != null) SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { content() }
            HorizontalDivider()
            HandedActions(handedness, Modifier.padding(horizontal = 8.dp)) {
                TextButton(onClick = back) { Text(stringResource(R.string.back)) }
            }
        }
    }
}
