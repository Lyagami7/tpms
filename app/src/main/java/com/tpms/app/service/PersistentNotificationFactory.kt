package com.tpms.app.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.tpms.app.R
import com.tpms.app.TpmsApplication
import com.tpms.app.data.repository.TpmsRepository
import com.tpms.app.ui.label
import com.tpms.app.ui.main.MainActivity
import com.tpms.app.ui.widget.WidgetRemoteViews
import com.tpms.app.ui.widget.WidgetSnapshot

/** What the persistent notification shows; equal contents look the same (the re-post key). */
internal data class PersistentNotificationContent(
    val snapshot: WidgetSnapshot,
    val statusLine: String,
    val faultLabel: String?,
    val protocolUnhealthy: Boolean
)

/** The monitoring service's ongoing notification: what it shows and how it is built. Stateless. */
internal object PersistentNotificationFactory {

    const val NOTIFICATION_ID = 1001

    /** Everything the persistent notification shows for [snapshot], also its re-post key. */
    fun content(context: Context, repository: TpmsRepository, snapshot: WidgetSnapshot) =
        PersistentNotificationContent(
            snapshot = snapshot,
            // Coarse ages: exact seconds would change the text, and re-post it, every second.
            statusLine = repository.serviceStatusLine(coarse = true),
            faultLabel = repository.usbFault.value?.label(context),
            protocolUnhealthy = repository.isProtocolUnhealthy()
        )

    fun build(context: Context, content: PersistentNotificationContent): Notification {
        val snapshot = content.snapshot
        val faultLabel = content.faultLabel
        val collapsed = WidgetRemoteViews.forNotificationCollapsed(context, snapshot)
        val expanded = WidgetRemoteViews.forNotificationExpanded(context, snapshot, content.statusLine)
        // Custom views hide the content text; the sub text stays visible in the notification header.
        val summary = buildString {
            append(WidgetRemoteViews.summaryLine(snapshot))
            faultLabel?.let { append(" · ").append(it) }
            if (content.protocolUnhealthy) {
                append(" · ")
                append(context.getString(R.string.notification_protocol_warn))
            }
        }

        return NotificationCompat.Builder(context, TpmsApplication.CHANNEL_STATUS)
            .setContentTitle(context.getString(R.string.notification_service_running))
            .setContentText(summary)
            .setSubText(faultLabel)
            .setCustomContentView(collapsed)
            .setCustomBigContentView(expanded)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setSmallIcon(R.drawable.ic_stat_tpms)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, 0,
                    Intent(context, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .addAction(
                android.R.drawable.ic_menu_search,
                context.getString(R.string.notification_action_check),
                PendingIntent.getService(
                    context, 1,
                    Intent(context, TpmsMonitorService::class.java).apply {
                        action = TpmsMonitorService.ACTION_CHECK_NOW
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .build()
    }
}
