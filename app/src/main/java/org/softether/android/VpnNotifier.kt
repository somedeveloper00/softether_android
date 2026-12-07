package org.softether.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon

internal object VpnNotifier {
    private const val CHANNEL = "vpn"
    const val ID = 2

    fun createChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "VPN", NotificationManager.IMPORTANCE_LOW))
    }

    fun build(context: Context, label: String, phase: TunnelPhase): Notification {
        val localized = AppLanguage.localized(context)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(context, 1, VpnEngine.stopIntent(context), flags)
        val notification = Notification.Builder(context, CHANNEL)
            .setContentTitle(localized.getString(R.string.app_name))
            .setContentText(localized.getString(R.string.session_status, localized.getString(phase.labelRes), label))
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
        when (phase) {
            TunnelPhase.CONNECTED -> notification.addAction(Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_media_pause),
                localized.getString(R.string.pause_vpn),
                PendingIntent.getService(context, 2, VpnEngine.pauseIntent(context), flags)).build())
            TunnelPhase.PAUSED -> notification.addAction(Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_media_play),
                localized.getString(R.string.resume_vpn),
                VpnShortcutActivity.resumePendingIntent(context)).build())
            else -> Unit
        }
        if (phase != TunnelPhase.DISCONNECTING) {
            val stopLabel = when (phase) {
                TunnelPhase.CONNECTED, TunnelPhase.PAUSED, TunnelPhase.PAUSING -> R.string.disconnect
                else -> R.string.cancel
            }
            notification.addAction(Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
                localized.getString(stopLabel),
                stop).build())
        }
        return notification.build()
    }
}
