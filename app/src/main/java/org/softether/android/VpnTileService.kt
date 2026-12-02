package org.softether.android

import android.annotation.SuppressLint
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class VpnTileService : TileService() {
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = CoroutineScope(Dispatchers.Main.immediate).launch {
            VpnEngine.state.collect { state ->
                val context = AppLanguage.localized(this@VpnTileService)
                qsTile?.apply {
                    label = context.getString(R.string.shortcut_label)
                    subtitle = context.getString(state.shortcutStatusRes)
                    this.state = when {
                        !state.active -> Tile.STATE_INACTIVE
                        state.phase == TunnelPhase.DISCONNECTING -> Tile.STATE_UNAVAILABLE
                        else -> Tile.STATE_ACTIVE
                    }
                    updateTile()
                }
            }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        super.onStopListening()
    }

    override fun onDestroy() {
        listening?.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun(::openShortcut) else openShortcut()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openShortcut() {
        val state = VpnEngine.state.value
        if (state.active && state.phase == TunnelPhase.DISCONNECTING) return
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(VpnShortcutActivity.pendingIntent(this, state.active))
        } else {
            startActivityAndCollapse(VpnShortcutActivity.intent(this, state.active))
        }
    }
}
