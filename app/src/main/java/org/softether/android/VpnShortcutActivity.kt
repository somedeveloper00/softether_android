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
        private const val RESUME = "org.softether.android.shortcut.RESUME"

        private fun intent(context: Context, action: String) =
            Intent(context, VpnShortcutActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        internal fun intent(context: Context, state: TunnelState) = intent(context, when {
            state.phase == TunnelPhase.PAUSED -> RESUME
            state.active -> DISCONNECT
            else -> CONNECT
        })

        internal fun pendingIntent(context: Context, state: TunnelState): PendingIntent =
            PendingIntent.getActivity(context, 0, intent(context, state), PendingIntent.FLAG_IMMUTABLE)

        internal fun resumeIntent(context: Context) = intent(context, RESUME)

        internal fun resumePendingIntent(context: Context): PendingIntent =
            PendingIntent.getActivity(context, 0, resumeIntent(context), PendingIntent.FLAG_IMMUTABLE)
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
                if (state.active && !state.stopping) startService(VpnEngine.stopIntent(this))
                if (!state.active) VpnWidget.refresh(this)
            }
            RESUME -> if (state.phase == TunnelPhase.PAUSED) {
                // Prepare in the activity, including when a notification requests resume.
                if (VpnService.prepare(this) == null) {
                    startService(VpnEngine.resumeIntent(this))
                } else {
                    startService(VpnEngine.stopIntent(this))
                    startActivity(Intent(this, MainActivity::class.java))
                }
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
