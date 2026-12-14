package com.tpms.app.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import com.tpms.app.R
import com.tpms.app.di.WidgetEntryPoint
import com.tpms.app.service.TpmsMonitorService
import com.tpms.app.ui.main.MainActivity
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

enum class WidgetLayoutKind {
    CAR,
    COMPACT,
    COLUMN,
    STATUS
}

object TpmsWidgetUpdater {

    private const val TAG = "TPMS_WIDGET"
    private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val ALL_PROVIDERS: List<Pair<Class<*>, WidgetLayoutKind>> = listOf(
        TpmsWidget::class.java to WidgetLayoutKind.CAR,
        TpmsWidgetCompact::class.java to WidgetLayoutKind.COMPACT,
        TpmsWidgetColumn::class.java to WidgetLayoutKind.COLUMN,
        TpmsWidgetStatus::class.java to WidgetLayoutKind.STATUS
    )

    fun refreshWidgets(
        context: Context,
        providerClass: Class<*>,
        layoutKind: WidgetLayoutKind,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        preferPersisted: Boolean,
        onComplete: (() -> Unit)? = null
    ) {
        widgetScope.launch {
            try {
                val builder = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    WidgetEntryPoint::class.java
                ).widgetSnapshotBuilder()
                val snapshot = builder.build(context, preferPersisted = preferPersisted)
                for (appWidgetId in appWidgetIds) {
                    pushUpdate(context, appWidgetManager, layoutKind, appWidgetId, snapshot)
                }
                // The service's widget gate did not see this push: it redraws from live data.
                // Guarded: a failed start must not replace the good snapshot with the offline one below.
                runCatching { TpmsMonitorService.start(context, widgetsDrawn = true) }
            } catch (error: Exception) {
                Log.w(TAG, "Widget refresh failed", error)
                val empty = WidgetSnapshot.empty(context)
                for (appWidgetId in appWidgetIds) {
                    pushUpdate(context, appWidgetManager, layoutKind, appWidgetId, empty)
                }
                // The offline fallback must not stay up while a running service has data.
                runCatching { TpmsMonitorService.start(context, widgetsDrawn = true) }
            } finally {
                onComplete?.invoke()
            }
        }
    }

    /** Pushes [snapshot] to every placed widget; true if every push succeeded (also when none is placed). */
    fun pushUpdateAll(context: Context, snapshot: WidgetSnapshot): Boolean = try {
        val manager = AppWidgetManager.getInstance(context)
        var allPushed = true
        ALL_PROVIDERS.forEach { (providerClass, layoutKind) ->
            val ids = manager.getAppWidgetIds(ComponentName(context, providerClass))
            ids.forEach { id ->
                if (!pushUpdate(context, manager, layoutKind, id, snapshot)) allPushed = false
            }
        }
        allPushed
    } catch (error: Exception) {
        Log.w(TAG, "Widget pushUpdateAll failed", error)
        false
    }

    /** Pushes [snapshot] to widget [appWidgetId]; false if it failed (logged). */
    fun pushUpdate(
        context: Context,
        manager: AppWidgetManager,
        layoutKind: WidgetLayoutKind,
        appWidgetId: Int,
        snapshot: WidgetSnapshot
    ): Boolean {
        return try {
            val views = when (layoutKind) {
                WidgetLayoutKind.CAR -> {
                    val (widthDp, heightDp) = widgetSizeDp(context, manager, appWidgetId)
                    WidgetRemoteViews.forWidgetCar(context, snapshot, widthDp, heightDp)
                }
                WidgetLayoutKind.COMPACT -> WidgetRemoteViews.forWidgetCompact(context, snapshot)
                WidgetLayoutKind.COLUMN -> WidgetRemoteViews.forWidgetColumn(context, snapshot)
                WidgetLayoutKind.STATUS -> WidgetRemoteViews.forWidgetStatus(context, snapshot)
            }
            val intent = PendingIntent.getActivity(
                context, 0,
                MainActivity.newIntent(context),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_container, intent)
            manager.updateAppWidget(appWidgetId, views)
            true
        } catch (error: Exception) {
            Log.w(TAG, "Widget update failed for id=$appWidgetId", error)
            false
        }
    }

    /**
     * The widget's size in dp as the launcher reports it: landscape (head units) = max width ×
     * min height, portrait = min width × max height; the provider's minimum before the first report.
     */
    private fun widgetSizeDp(context: Context, manager: AppWidgetManager, appWidgetId: Int): Pair<Float, Float> {
        val options = manager.getAppWidgetOptions(appWidgetId)
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val width = options.getInt(
            if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH
        )
        val height = options.getInt(
            if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT
        )
        return if (width > 0 && height > 0) width.toFloat() to height.toFloat() else DEFAULT_CAR_WIDTH_DP to DEFAULT_CAR_HEIGHT_DP
    }

    /** tpms_widget_info.xml minWidth × minHeight. */
    private const val DEFAULT_CAR_WIDTH_DP = 480f
    private const val DEFAULT_CAR_HEIGHT_DP = 280f

    fun hasAnyActiveWidget(context: Context): Boolean =
        ALL_PROVIDERS.any { (providerClass, _) ->
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, providerClass))
                .isNotEmpty()
        }
}
