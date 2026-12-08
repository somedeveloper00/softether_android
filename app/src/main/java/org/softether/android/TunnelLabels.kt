package org.softether.android

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource

internal val TunnelPhase.labelRes: Int
    get() = when (this) {
        TunnelPhase.CONNECTING -> R.string.phase_connecting
        TunnelPhase.CONNECTED -> R.string.phase_connected
        TunnelPhase.WAITING_FOR_NETWORK -> R.string.phase_waiting
        TunnelPhase.RECONNECTING -> R.string.phase_reconnecting
        TunnelPhase.PAUSING -> R.string.phase_pausing
        TunnelPhase.PAUSED -> R.string.phase_paused
        TunnelPhase.DISCONNECTING -> R.string.phase_disconnecting
    }

internal val TunnelState.shortcutStatusRes: Int
    get() = when {
        active -> phase.labelRes
        error != null -> R.string.error_vpn_failed
        else -> R.string.shortcut_disconnected
    }

// The service and JNI engine publish diagnostics in English. Translate known
// messages at the UI boundary so a language change also updates existing errors.
private val tunnelErrorResources = mapOf(
    "The mobile network changed." to R.string.error_mobile_changed,
    "Could not start the SoftEther session." to R.string.error_session_start,
    "VPN connection failed." to R.string.error_vpn_failed,
    "VPN permission was revoked." to R.string.error_vpn_revoked,
    "Relay connection failed." to R.string.error_relay_failed,
    "Relay connection timed out." to R.string.error_relay_timeout,
    "The relay disconnected." to R.string.error_relay_disconnected,
    "The network changed." to R.string.error_network_changed,
    "The relay did not provide an IPv4 address." to R.string.error_ipv4,
    "The relay did not provide an internet gateway. Choose another relay." to R.string.error_gateway,
    "The relay did not provide a DNS server." to R.string.error_dns,
    "Android could not create the VPN interface." to R.string.error_interface,
    "The relay did not assign an IP address. Try another relay or transport." to R.string.error_dhcp,
    "The relay stopped responding. Select it to retry, or choose another relay." to R.string.error_relay_stopped,
    "The relay did not present a server certificate." to R.string.error_certificate_missing,
    "The relay certificate changed. Select another relay." to R.string.error_certificate_changed,
    "Could not remember the relay certificate." to R.string.error_certificate_save,
    "Could not load the SoftEther native engine." to R.string.error_native_engine,
    "Could not resolve the SoftEther UDP registry." to R.string.error_udp_registry_dns,
    "The SoftEther UDP registry did not respond in time." to R.string.error_udp_registry_timeout,
    "The SoftEther UDP registry has no endpoint for this relay." to R.string.error_udp_no_endpoint,
    "The SoftEther UDP registry found multiple servers at this relay's address." to R.string.error_udp_ambiguous_endpoint,
    "The SoftEther UDP registry returned an invalid endpoint for this relay." to R.string.error_udp_invalid_endpoint,
    "Android could not use the SoftEther UDP socket." to R.string.error_udp_socket,
    "The SoftEther UDP socket stopped responding." to R.string.error_udp_socket_stopped,
    "The relay did not establish a SoftEther UDP session." to R.string.error_udp_session,
)
private val nativeErrorCode = Regex("""\((\d+)\)\s*$""")

@Composable
internal fun tunnelErrorLabel(error: String): String {
    val resource = tunnelErrorResources[error]
    if (resource != null) return stringResource(resource)
    val language = LocalConfiguration.current.locales[0].language
    if (AppLanguage.entries.none { it.tag.substringBefore('-') == language && it != AppLanguage.SYSTEM && it != AppLanguage.ENGLISH }) {
        return error
    }
    val code = nativeErrorCode.find(error)?.groupValues?.get(1)?.toIntOrNull()
    return if (code == null) error else stringResource(R.string.error_native_code, code)
}
