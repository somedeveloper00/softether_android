package org.softether.android

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.view.View
import android.widget.RemoteViews

class VpnWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, views(context))
    }

    companion object {
        internal fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, VpnWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context))
        }

        private fun views(context: Context): RemoteViews {
            val state = VpnEngine.state.value
            val localized = AppLanguage.localized(context)
            val stopping = state.active && state.phase == TunnelPhase.DISCONNECTING
            val action = when {
                stopping -> null
                state.active -> if (state.phase == TunnelPhase.CONNECTED) R.string.disconnect else R.string.cancel
                VpnConnection.last(context) != null -> R.string.shortcut_connect
                else -> R.string.shortcut_choose_relay
            }
            val status = localized.getString(state.shortcutStatusRes)
            return RemoteViews(context.packageName, R.layout.vpn_widget).apply {
                setTextViewText(R.id.widget_title, action?.let { localized.getString(it) } ?: status)
                setTextViewText(R.id.widget_status, status)
                setViewVisibility(R.id.widget_status, if (stopping) View.GONE else View.VISIBLE)
                setOnClickPendingIntent(android.R.id.background,
                    if (stopping) null else VpnShortcutActivity.pendingIntent(context, state.active))
            }
        }
    }
}
