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
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(context, 1, VpnEngine.stopIntent(context), flags)
        return Notification.Builder(context, CHANNEL)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText("${phase.title} · $label")
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
                if (phase == TunnelPhase.CONNECTED) "Disconnect" else "Cancel", stop).build())
            .build()
    }
}
