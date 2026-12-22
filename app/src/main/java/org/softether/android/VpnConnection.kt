package org.softether.android

import android.content.Context
import android.content.Intent
import org.softether.android.directory.Relay
import org.softether.android.directory.WindowsRelayDirectory

internal data class VpnConnection(
    val ip: String, val name: String, val transport: Transport, val tcp: Int, val udp: Int,
    val attemptId: Long = 0L,
) {
    constructor(relay: Relay, transport: Transport, attemptId: Long = 0L) : this(
        relay.ip, relay.host.ifBlank { relay.ip }, transport, relay.tcp ?: 0, relay.udpPort ?: 0, attemptId,
    )

    fun freshUdpPort(mappedPort: Int?, rows: List<Relay>): Int? =
        WindowsRelayDirectory.udpPort(ip, name, rows)?.takeUnless { it == udp || it == mappedPort }

    fun putExtras(intent: Intent): Intent = intent.putExtra("ip", ip).putExtra("name", name)
        .putExtra("transport", transport.name).putExtra("tcp", tcp).putExtra("udp", udp)
        .putExtra("attemptId", attemptId)

    fun remember(context: Context) {
        preferences(context).edit().putString("ip", ip).putString("name", name)
            .putString("transport", transport.name).putInt("tcp", tcp).putInt("udp", udp).apply()
    }

    companion object {
        private fun preferences(context: Context) =
            context.getSharedPreferences("last-vpn-connection", Context.MODE_PRIVATE)

        fun last(context: Context): VpnConnection? {
            val prefs = preferences(context)
            val ip = prefs.getString("ip", null) ?: return null
            val name = prefs.getString("name", null) ?: return null
            val transport = transport(prefs.getString("transport", null)) ?: return null
            return VpnConnection(ip, name, transport, prefs.getInt("tcp", 0), prefs.getInt("udp", 0))
        }

        fun from(intent: Intent): VpnConnection? {
            val ip = intent.getStringExtra("ip") ?: return null
            val name = intent.getStringExtra("name") ?: return null
            val transport = transport(intent.getStringExtra("transport")) ?: return null
            return VpnConnection(
                ip, name, transport,
                intent.getIntExtra("tcp", 0), intent.getIntExtra("udp", 0),
                intent.getLongExtra("attemptId", 0L),
            )
        }

        private fun transport(name: String?) = Transport.entries.firstOrNull { it.name == name }
    }
}
