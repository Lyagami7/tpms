package com.tpms.app.service

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.tpms.app.data.persistence.ServiceHeartbeatStore
import com.tpms.app.data.repository.TpmsRepository
import com.tpms.app.data.settings.SettingsStore
import com.tpms.app.domain.MonitoringHealthPolicy
import com.tpms.app.domain.RepostGate
import com.tpms.app.ui.label
import com.tpms.app.ui.widget.TpmsWidget
import com.tpms.app.ui.widget.WidgetSnapshot
import com.tpms.app.ui.widget.WidgetSnapshotBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What the monitoring service shows outside the app, refreshed by one UI job on [scope] when the
 * wheels, the state or the USB fault change (≤ 1 / s), on a 30 s tick and on request: one
 * [WidgetSnapshot] for the home screen widgets and the floating panel, the "monitoring not working"
 * feed of the alert coordinator, the heartbeat, and the persistent notification (on the main
 * thread). Owned by the service; [context] is the service itself (its locale).
 *
 * Threads: [ensureRunning]/[stop], [onConfigurationChanged], [foregroundNotification] and
 * [onForegroundPosted] run on the main thread; [requestRefresh] and [requestWidgetRedraw] from any.
 */
internal class ServiceOutputs(
    private val context: Context,
    private val scope: CoroutineScope,
    private val repository: TpmsRepository,
    private val widgetSnapshotBuilder: WidgetSnapshotBuilder,
    private val settingsStore: SettingsStore,
    private val floatingOverlayController: FloatingOverlayController,
    private val heartbeatStore: ServiceHeartbeatStore,
    private val monitoringHealthNotifier: MonitoringHealthNotifier,
    private val alertCoordinator: AlertCoordinator,
    /** True once the service is destroyed: queued main-thread posts must not reach the coordinator. */
    private val isDestroyed: () -> Boolean
) {
    private var job: Job? = null
    private var lastHeartbeatAtMs = 0L

    /** Skips pushing an unchanged snapshot to the widgets; UI job only, see [updateWidget]. */
    private val widgetGate = RepostGate<WidgetSnapshot>(WIDGET_REPUSH_MS)

    /**
     * Set on the main thread by [onConfigurationChanged] and by [requestWidgetRedraw], taken by the
     * UI job, which alone touches [widgetGate]: the gate stays single-threaded, and a request
     * landing during a push is not lost (the flag is still set for the next refresh).
     */
    private val widgetRedrawRequested = AtomicBoolean(false)

    /** Skips re-posting a persistent notification that would look the same; main thread only. */
    private val notificationGate = RepostGate<PersistentNotificationContent>(NOTIFICATION_REPOST_MS)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Forces an immediate UI/widget/notification refresh. */
    private val refreshRequests = Channel<Unit>(Channel.CONFLATED)

    /** Starts the UI job unless it is running. */
    fun ensureRunning() {
        if (job?.isActive != true) start()
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    fun requestRefresh() {
        refreshRequests.trySend(Unit)
    }

    /** A widget provider drew its widgets itself: the widget gate no longer matches them. */
    fun requestWidgetRedraw() {
        widgetRedrawRequested.set(true)
        refreshRequests.trySend(Unit)
    }

    /**
     * Orientation, density, night mode or language change what the same snapshot draws (car widget
     * size and bitmap, captions from resources, notification texts): redraw the widgets and re-post
     * the notification once, even if the snapshot is unchanged.
     */
    fun onConfigurationChanged() {
        widgetRedrawRequested.set(true)
        notificationGate.forget()
        refreshRequests.trySend(Unit)
    }

    /** The persistent notification for a foreground promotion, its snapshot built here. Main thread. */
    fun foregroundNotification(): Notification =
        PersistentNotificationFactory.build(context, notificationContent(snapshot = null))

    /** startForeground posted its own content: the next refresh must not be skipped against an older key. */
    fun onForegroundPosted() {
        notificationGate.forget()
    }

    private fun start() {
        job?.cancel()
        job = scope.launch {
            val ticker = flow {
                while (true) {
                    emit(Unit)
                    delay(UI_TICK_MS)
                }
            }
            merge(
                repository.wheels.map { },
                repository.state.map { },
                repository.usbFault.map { },
                ticker,
                refreshRequests.receiveAsFlow()
            )
                .conflate()
                .collect {
                    refreshOutputs()
                    delay(UI_MIN_INTERVAL_MS)
                }
        }
    }

    private suspend fun refreshOutputs() {
        // One snapshot for the widgets, the floating panel and the notification.
        // Cancellable: a plain runCatching would swallow the cancellation of the UI job.
        val snapshot = runCatchingCancellable { widgetSnapshotBuilder.build(context) }.getOrNull()
        if (snapshot != null) {
            runCatchingCancellable { updateWidget(snapshot) }
            runCatchingCancellable { updateFloatingOverlay(snapshot) }
        }
        runCatchingCancellable { evaluateMonitoringHealth() }
        recordHeartbeatIfDue()
        withContext(Dispatchers.Main) {
            runCatching { refreshPersistentNotification(snapshot) }
        }
    }

    private suspend fun recordHeartbeatIfDue() {
        val now = System.currentTimeMillis()
        if (now - lastHeartbeatAtMs < HEARTBEAT_INTERVAL_MS) return
        lastHeartbeatAtMs = now
        runCatchingCancellable { heartbeatStore.recordBeat() }
    }

    /**
     * Re-posts the persistent notification when what it shows changed ([PersistentNotificationContent]
     * with coarse ages), and at least every [NOTIFICATION_REPOST_MS]. Main thread.
     */
    private fun refreshPersistentNotification(snapshot: WidgetSnapshot?) {
        val content = notificationContent(snapshot)
        val now = SystemClock.elapsedRealtime()
        if (!notificationGate.shouldPost(content, now)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(
            PersistentNotificationFactory.NOTIFICATION_ID,
            PersistentNotificationFactory.build(context, content)
        )
        notificationGate.posted(content, now)
    }

    /** [snapshot] is the UI refresh's; without one (first promotion, failed build) it is built here. */
    private fun notificationContent(snapshot: WidgetSnapshot?): PersistentNotificationContent =
        PersistentNotificationFactory.content(
            context,
            repository,
            snapshot ?: widgetSnapshotBuilder.buildNow(context)
        )

    private fun evaluateMonitoringHealth() {
        val connection = repository.connectionSnapshot()
        val blind = MonitoringHealthPolicy.isBlind(
            hasWheels = connection.hasData,
            hasLiveSession = connection.hasLiveSession,
            streamingWithoutFrames = connection.protocol?.streamsContinuously == true &&
                repository.isProtocolUnhealthy()
        )
        val due = monitoringHealthNotifier.evaluate(blind)
        val reason = repository.usbFault.value?.label(context)
        mainHandler.post { if (!isDestroyed()) alertCoordinator.setMonitoringBlind(due, reason) }
    }

    /**
     * Pushes [snapshot] to the home screen widgets when it differs from the last successful push
     * (the car widget renders a bitmap and sends it to the launcher), after a configuration change,
     * and at least every [WIDGET_REPUSH_MS] in case the launcher lost it. UI job only.
     */
    private fun updateWidget(snapshot: WidgetSnapshot) {
        if (widgetRedrawRequested.getAndSet(false)) widgetGate.forget()
        val now = SystemClock.elapsedRealtime()
        if (!widgetGate.shouldPost(snapshot, now)) return
        // Off the main thread, like TpmsWidgetUpdater.refreshWidgets: the car widget renders a bitmap.
        val pushed = runCatching { TpmsWidget.pushUpdate(context, snapshot) }.getOrDefault(false)
        // A failed push is retried on the next refresh.
        if (pushed) widgetGate.posted(snapshot, now)
    }

    private suspend fun updateFloatingOverlay(snapshot: WidgetSnapshot) {
        if (!settingsStore.floatingOverlayEnabled.value) {
            withContext(Dispatchers.Main) { floatingOverlayController.hide(context) }
            return
        }
        withContext(Dispatchers.Main) {
            floatingOverlayController.showOrUpdate(
                context,
                snapshot,
                settingsStore.floatingOverlayPosition.value
            )
        }
    }

    private companion object {
        const val UI_MIN_INTERVAL_MS = 1_000L
        const val UI_TICK_MS = 30_000L
        /**
         * Each beat is a disk write. Beats come only from a UI refresh, so the real gap is 25–30 s (an
         * idle service refreshes on the 30 s UI tick): three beats still fit in
         * MonitoringHealthPolicy.SERVICE_HEARTBEAT_STALE_MS (90 s).
         */
        const val HEARTBEAT_INTERVAL_MS = 25_000L
        const val WIDGET_REPUSH_MS = 60_000L
        /** An unchanged persistent notification is still re-posted this often. */
        const val NOTIFICATION_REPOST_MS = 60_000L
    }
}
