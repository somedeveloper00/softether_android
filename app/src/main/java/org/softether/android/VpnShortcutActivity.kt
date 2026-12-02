package org.softether.android

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

class VpnShortcutActivity : ComponentActivity() {
    companion object {
        private const val CONNECT = "org.softether.android.shortcut.CONNECT"
        private const val DISCONNECT = "org.softether.android.shortcut.DISCONNECT"

        internal fun intent(context: Context, disconnect: Boolean) =
            Intent(context, VpnShortcutActivity::class.java)
                .setAction(if (disconnect) DISCONNECT else CONNECT)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        internal fun pendingIntent(context: Context, disconnect: Boolean): PendingIntent =
            PendingIntent.getActivity(context, 0, intent(context, disconnect), PendingIntent.FLAG_IMMUTABLE)
    }

    private var handled = false
    private var pending: Intent? = null
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) pending?.let(::startForegroundService)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handled = savedInstanceState?.getBoolean("handled") == true
        @Suppress("DEPRECATION")
        pending = savedInstanceState?.getParcelable("pending")
    }

    override fun onPostResume() {
        super.onPostResume()
        if (handled) return
        handled = true
        val state = VpnEngine.state.value
        when (intent.action) {
            DISCONNECT -> {
                if (state.active && state.phase != TunnelPhase.DISCONNECTING) startService(VpnEngine.stopIntent(this))
                if (!state.active) VpnWidget.refresh(this)
            }
            CONNECT -> if (!state.active) {
                val connection = VpnConnection.last(this)
                if (connection == null) {
                    startActivity(Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                } else {
                    val connect = VpnEngine.shortcutConnectIntent(this, connection)
                    val prompt = VpnService.prepare(this)
                    if (prompt != null) {
                        pending = connect
                        consent.launch(prompt)
                        return
                    }
                    startForegroundService(connect)
                }
            }
        }
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("handled", handled)
        outState.putParcelable("pending", pending)
        super.onSaveInstanceState(outState)
    }
}
