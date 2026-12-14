package com.tpms.app.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tpms.app.R
import com.tpms.app.TpmsApplication
import com.tpms.app.data.diagnostics.ServiceHealth
import com.tpms.app.data.persistence.ServiceHeartbeatStore
import com.tpms.app.data.repository.TpmsRepository
import com.tpms.app.data.settings.AppLocale
import com.tpms.app.data.settings.SettingsStore
import com.tpms.app.data.usb.DongleSession
import com.tpms.app.data.usb.UsbDebugLog
import com.tpms.app.domain.MonitoringHealthPolicy
import com.tpms.app.domain.PreviousRun
import com.tpms.app.domain.RecoveryAction
import com.tpms.app.domain.RecoveryDecision
import com.tpms.app.domain.RecoveryState
import com.tpms.app.domain.RepostGate
import com.tpms.app.domain.SessionOutcome
import com.tpms.app.domain.SessionRecoveryPolicy
import com.tpms.app.domain.SleepKillDetector
import com.tpms.app.domain.SuspendDetector
import com.tpms.app.domain.TripBoundary
import com.tpms.app.domain.UsbFault
import com.tpms.app.domain.WakeAction
import com.tpms.app.domain.WakeDecision
import com.tpms.app.domain.WakeSession
import com.tpms.app.domain.model.TpmsState
import com.tpms.app.ui.label
import com.tpms.app.ui.main.MainActivity
import com.tpms.app.ui.widget.TpmsWidget
import com.tpms.app.ui.widget.WidgetRemoteViews
import com.tpms.app.ui.widget.WidgetSnapshot
import com.tpms.app.ui.widget.WidgetSnapshotBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

@AndroidEntryPoint
class TpmsMonitorService : Service() {

    @Inject lateinit var repository: TpmsRepository
    @Inject lateinit var alertCoordinator: AlertCoordinator
    @Inject lateinit var monitoringHealthNotifier: MonitoringHealthNotifier
    @Inject lateinit var heartbeatStore: ServiceHeartbeatStore
    @Inject lateinit var settingsStore: SettingsStore
    @Inject lateinit var widgetSnapshotBuilder: WidgetSnapshotBuilder
    @Inject lateinit var serviceHealth: ServiceHealth
    @Inject lateinit var floatingOverlayController: FloatingOverlayController
    @Inject lateinit var debugLog: UsbDebugLog
    @Inject lateinit var usbPermissionRequester: UsbPermissionRequester

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sessionJob: Job? = null
    private var uiJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var intentionalStop = false

    /**
     * Set in onDestroy: alert callbacks still queued on the main looper must not post any more, and
     * the session loop (IO) must not open or post anything after it.
     */
    @Volatile private var destroyed = false
    private var foregroundRefused = false
    private var lastHeartbeatAtMs = 0L

    /** Skips pushing an unchanged snapshot to the widgets; UI job only, see [updateWidget]. */
    private val widgetGate = RepostGate<WidgetSnapshot>(WIDGET_REPUSH_MS)

    /**
     * Set on the main thread by [onConfigurationChanged] and by a start with [EXTRA_WIDGETS_DRAWN],
     * taken by the UI job, which alone touches [widgetGate]: the gate stays single-threaded, and a
     * request landing during a push is not lost (the flag is still set for the next refresh).
     */
    private val widgetRedrawRequested = AtomicBoolean(false)

    /** Skips re-posting a persistent notification that would look the same; main thread only. */
    private val notificationGate = RepostGate<PersistentNotificationContent>(NOTIFICATION_REPOST_MS)
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Wake counters, bumped before [wakeBell] rings. A wait honours only bumps newer than a snapshot
     * the loop takes before the work the wait follows: the search wait from the top of the no-dongle
     * iteration (before findDongle), the post-session wait from the moment the session ended. So a
     * wake sent while a session was live does not cut the next wait short, but one sent during the
     * search, the open or the session cleanup is not lost.
     * - [searchWakes]: every wake (user start, CHECK_NOW, SCREEN_ON, attach, permission) — cuts
     *   the no-dongle search wait.
     * - [pauseBreaks]: only wakes that reset recovery (SCREEN_ON, attach, permission) — may also
     *   cut a recovery pause (the reopen delay, incl. the 30 s silent-dongle pause).
     */
    private val searchWakes = AtomicLong()
    private val pauseBreaks = AtomicLong()
    private val wakeBell = Channel<Unit>(Channel.CONFLATED)

    /** Forces an immediate UI/widget/notification refresh. */
    private val uiRefresh = Channel<Unit>(Channel.CONFLATED)

    /** Set by a wake; the session loop drops its search backoff back to the minimum. */
    private val searchIntervalReset = AtomicBoolean(false)

    private val suspendDetector = SuspendDetector({ SystemClock.elapsedRealtime() - SystemClock.uptimeMillis() })

    /** This process saw a SCREEN_OFF; its next SCREEN_ON means it survived a sleep. */
    @Volatile private var sawScreenOff = false

    /** Wall time the screen went off (or this process started with it off); null while it is on. */
    @Volatile private var screenOffAtMs: Long? = null

    // SCREEN_ON/OFF are only delivered to runtime-registered receivers.
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> onScreenOn()
                Intent.ACTION_SCREEN_OFF -> {
                    suspendDetector.onScreenOff()
                    sawScreenOff = true
                    screenOffAtMs = System.currentTimeMillis()
                    // Blocking (a tiny write): FYT may kill the process right after the screen goes off.
                    runCatching { heartbeatStore.recordScreenOffBlocking() }
                    debugLog.info("Power", "SCREEN_OFF")
                    // Screen off pauses alert windows and signals.
                    runCatching { alertCoordinator.update() }
                }
            }
        }
    }
    private var screenReceiverRegistered = false

    /** The session [onScreenOn] is reopening; its death is not counted as a silent session. */
    @Volatile private var wakeClosedSession: DongleSession? = null

    // FYT ACC broadcasts come from other apps, so this one is exported. Logged only, for hardware checks.
    private val accReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            debugLog.info("Power", "ACC event (runtime): ${intent.action}")
        }
    }
    private var accReceiverRegistered = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    /**
     * Orientation, density, night mode or language change what the same snapshot draws (car widget
     * size and bitmap, captions from resources, notification texts): redraw the widgets and re-post
     * the notification once, even if the snapshot is unchanged.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        widgetRedrawRequested.set(true)
        notificationGate.forget()
        uiRefresh.trySend(Unit)
    }

    override fun onCreate() {
        super.onCreate()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tpms:session").apply {
            setReferenceCounted(false)
        }

        // Any start (also CHECK_NOW / MUTE after a process kill): load the persisted alert state,
        // drop alert notifications of an earlier process (the coordinator re-posts current ones).
        runCatching { alertCoordinator.onServiceCreated() }
            .onFailure { debugLog.exception("Service", it, "alert coordinator start") }
        // Alerts follow the wheels and the session (live or not); the coordinator decides
        // windows, signals and notifications.
        // Conflated: a reading moves the wheels and the state together; one recompute covers both.
        serviceScope.launch(Dispatchers.Main) {
            merge(repository.wheels.map { }, repository.state.map { }).conflate().collect {
                if (!destroyed) runCatching { alertCoordinator.update() }
                    .onFailure { debugLog.exception("Service", it, "alert update") }
            }
        }

        // Started during sleep (START_STICKY / liveness alarm): no SCREEN_OFF will come, seed the baseline.
        if (!pm.isInteractive) suspendDetector.onScreenOff()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        reportPreviousRestart()
        // Before the screen receiver: the previous run must be read before this process records screen events.
        val previousRun = checkPreviousRun()
        if (!pm.isInteractive) screenOffAtMs = previousRun?.lastScreenOffMs ?: System.currentTimeMillis()
        // Started after a sleep this process did not see end (killed in sleep, reboot): a new trip,
        // alerts still active must ring again.
        if (TripBoundary.startsOnProcessStart(previousRun, currentBootCount(), pm.isInteractive)) {
            debugLog.info("Service", "New trip on start: alert episodes reset")
            runCatching { alertCoordinator.onNewTrip() }
                .onFailure { debugLog.exception("Service", it, "alert new trip") }
        }
        screenReceiverRegistered = runCatching {
            ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        val accFilter = IntentFilter().apply { BootReceiver.ACC_ACTIONS.forEach { addAction(it) } }
        accReceiverRegistered = runCatching {
            ContextCompat.registerReceiver(this, accReceiver, accFilter, ContextCompat.RECEIVER_EXPORTED)
        }.isSuccess
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every start may come from startForegroundService(): promote before anything else.
        if (!promoteToForeground(buildPersistentNotification())) {
            foregroundRefused = true
            stopSelf(startId)
            return START_NOT_STICKY
        }
        foregroundRefused = false
        // startForeground posted its own content: the next refresh must not be skipped against an older key.
        notificationGate.forget()

        when (intent?.action) {
            // From an attention notification: banners and signals of attention stop for 30 min.
            ACTION_MUTE -> alertCoordinator.muteAttention()
            // «Понятно» from a fault notification.
            ACTION_ACKNOWLEDGE -> alertCoordinator.acknowledge()
            ACTION_STOP -> {
                intentionalStop = true
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CHECK_NOW -> {
                // A manual check / settings change only wakes the search; attach also resets recovery.
                if (intent.getBooleanExtra(EXTRA_DEVICE_ATTACHED, false)) onHeadUnitWake() else wakeSearch()
                uiRefresh.trySend(Unit)
            }
            ACTION_RECONNECT_USB -> reconnectUsb()
            ACTION_USB_DETACHED -> onUsbDetached(intent.getStringExtra(EXTRA_DEVICE_NAME))
            else -> {
                ServiceStoppedNotifier.dismiss(this)
                // Present current alerts by the persisted state (live data only: no re-ring after a restart).
                runCatching { alertCoordinator.update() }
                    .onFailure { debugLog.exception("Service", it, "alert resync") }
                BootStartScheduler.cancel(this)
                ServiceLivenessScheduler.schedule(this)
                // Re-post the USB permission notification if still needed (dismissed on the last stop,
                // or notifications allowed since); a plain start comes with every app resume.
                runCatching { usbPermissionRequester.resyncNotification() }
                    .onFailure { debugLog.exception("Service", it, "permission notification resync") }
                // App / FrontApp / widget tap: wake the search, but keep recovery and any running
                // recovery pause (like a manual check). Periodic starts (START_STICKY, boot,
                // liveness alarm, widget refresh) don't wake anything.
                if (intent?.getBooleanExtra(EXTRA_USER_START, false) == true) wakeSearch()
                // A widget provider drew its widgets itself: the widget gate no longer matches them.
                if (intent?.getBooleanExtra(EXTRA_WIDGETS_DRAWN, false) == true) {
                    widgetRedrawRequested.set(true)
                    uiRefresh.trySend(Unit)
                }
            }
        }

        ensureMonitoring()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureMonitoring() {
        if (sessionJob?.isActive != true) startSessionLoop()
        if (uiJob?.isActive != true) startUiUpdates()
    }

    /** False when the system refuses a foreground start (API 31+ background-start restrictions). */
    private fun promoteToForeground(notification: Notification): Boolean = try {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                // connectedDevice only: on Android 15+ a dataSync service is limited to 6 h a day
                // (onTimeout, then the process is killed), and a USB dongle is a connected device.
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            }
            else -> startForeground(NOTIF_ID, notification)
        }
        true
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException extends IllegalStateException.
        onForegroundRefused(e)
    } catch (e: SecurityException) {
        // API 34+: connectedDevice type prerequisites not met.
        onForegroundRefused(e)
    }

    private fun onForegroundRefused(error: Exception): Boolean {
        debugLog.error("Service", "startForeground refused: ${error.message}")
        serviceHealth.recordError("startForeground: ${error.message}")
        return false
    }

    override fun onDestroy() {
        destroyed = true
        sessionJob?.cancel()
        sessionJob = null
        uiJob?.cancel()
        uiJob = null
        repository.activeSession()?.let { session ->
            // Stopping the reader may wait on thread joins; keep it off the main thread.
            Thread({ repository.closeSession(session, "service stopped", keepSensors = false) }, "tpms-usb-close")
                .start()
        }
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenReceiverRegistered = false
        }
        if (accReceiverRegistered) {
            runCatching { unregisterReceiver(accReceiver) }
            accReceiverRegistered = false
        }
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        if (!intentionalStop) {
            ServiceStoppedNotifier.show(this)
        }
        floatingOverlayController.hide(this)
        // Alert notifications must not outlive monitoring; the next start re-syncs them. An
        // intentional stop also forgets their memory (the next monitoring session rings once again);
        // a system stop keeps it, like a process death.
        runCatching { alertCoordinator.onMonitoringStopped(intentional = intentionalStop) }
        runCatching { monitoringHealthNotifier.clear() }
        // The ongoing permission notification must not outlive monitoring; the next start re-syncs it.
        runCatching { usbPermissionRequester.onMonitoringStopped() }
        runCatching { heartbeatStore.markRunEndedBlocking() }
        // After a refused foreground start the liveness alarm is what retries later.
        if (!foregroundRefused) ServiceLivenessScheduler.cancel(this)
        serviceScope.cancel()
        super.onDestroy()
    }

    /**
     * Finds the dongle, opens a [DongleSession] and consumes it until it dies, then starts over.
     * The search interval grows while no dongle is found and resets once one opens or on a wake.
     */
    private fun startSessionLoop() {
        sessionJob?.cancel()
        sessionJob = serviceScope.launch {
            var searchIntervalMs = SEARCH_MIN_INTERVAL_MS
            while (isActive) {
                // Before the search: a wake during findDongle/openSession must still cut the wait.
                val searchSince = searchWakes.get()
                val dongle = repository.findDongle()
                // Without permission: asked once per dongle appearance, NO_PERMISSION + notification.
                runCatchingCancellable { usbPermissionRequester.onDongleScanned(dongle) }
                    .onFailure { debugLog.exception("Service", it, "permission policy") }
                if (destroyed) {
                    // onDestroy may have dismissed the permission notification while this scan
                    // posted it: dismiss again, and open nothing more.
                    runCatching { usbPermissionRequester.onMonitoringStopped() }
                    return@launch
                }
                val session = if (dongle != null && repository.hasUsbPermission(dongle)) {
                    var abandoned: SessionOutcome? = null
                    repository.openSession(dongle, onReaderStuck = { abandoned = it }) ?: run {
                        abandoned?.let { onOpenAbandonedStuck(it) } ?: onOpenFailed()
                        null
                    }
                } else {
                    null
                }
                if (session == null) {
                    repository.updateState(TpmsState.Disconnected)
                    awaitWake(searchIntervalMs, searchWakes, searchSince)
                    searchIntervalMs = if (searchIntervalReset.getAndSet(false)) {
                        SEARCH_MIN_INTERVAL_MS
                    } else {
                        (searchIntervalMs * 2).coerceAtMost(SEARCH_MAX_INTERVAL_MS)
                    }
                    continue
                }
                searchIntervalMs = SEARCH_MIN_INTERVAL_MS
                searchIntervalReset.set(false)

                var consumed = false
                val reason = try {
                    repository.consume(session) {
                        keepCpuAwake()
                        if (session.hasReceivedBytes) onBytes()
                    }.also { consumed = true }
                } finally {
                    // Cancelled or failed: the cleanup below is skipped, so close here (onDestroy closes
                    // only the session it sees, and this one may have opened after that; closing twice is
                    // harmless). Wheels are wiped only when the service is really stopping.
                    if (!consumed) {
                        repository.closeSession(
                            session,
                            if (destroyed) "service stopped" else "consumer ended",
                            keepSensors = !destroyed
                        )
                    }
                }
                // The session is over: wakes from here on (during cleanup) may cut the pause.
                val pauseSince = pauseBreaks.get()
                val stopped = repository.closeSession(session, reason)
                if (!stopped) serviceHealth.recordError("reader stuck after: $reason")
                val closedByWake = wakeClosedSession === session
                if (closedByWake) wakeClosedSession = null
                val outcome = SessionOutcome(
                    receivedBytes = session.hasReceivedBytes,
                    readerStopped = stopped,
                    closedByWake = closedByWake
                )
                val decision = applyRecoveryPolicy("reader stuck after: $reason") { state, lastRestartAtMs, now ->
                    SessionRecoveryPolicy.afterSession(outcome, state, lastRestartAtMs, now)
                }
                when (val action = decision.action) {
                    RecoveryAction.RestartProcess -> Unit
                    is RecoveryAction.Reopen -> awaitWake(action.delayMs, pauseBreaks, pauseSince)
                    null -> awaitWake(SessionRecoveryPolicy.REOPEN_DELAY_MS, pauseBreaks, pauseSince)
                }
            }
        }
    }

    private suspend fun onOpenFailed() {
        applyRecoveryPolicy("open failed while a reader is stuck") { state, lastRestartAtMs, now ->
            SessionRecoveryPolicy.afterOpenFailed(state, lastRestartAtMs, now)
        }
    }

    /**
     * The open failed after its session was built, and that session's reader could not be stopped:
     * counted like a session that ended with a stuck reader ([SessionRecoveryPolicy.afterSession]),
     * not as a plain failed open, whose rule ([SessionRecoveryPolicy.afterOpenFailed]) would see the
     * reader just counted and restart at once. A reopen decision is served by the loop's usual
     * search wait (1–5 s) instead of [SessionRecoveryPolicy.REOPEN_DELAY_MS].
     */
    private suspend fun onOpenAbandonedStuck(outcome: SessionOutcome) {
        applyRecoveryPolicy("reader stuck after a failed open") { state, lastRestartAtMs, now ->
            SessionRecoveryPolicy.afterSession(outcome, state, lastRestartAtMs, now)
        }
    }

    /**
     * Applies [decide] (given the last process restart time and now) to the recovery state and
     * restarts the process for [restartReason] when the decision says so. An unreadable restart
     * time counts as a restart just now: no restart is allowed, a stuck reader shows USB_STUCK
     * (as when [restartProcess] cannot save the time), so kills cannot loop.
     */
    private suspend fun applyRecoveryPolicy(
        restartReason: String,
        decide: (RecoveryState, Long?, Long) -> RecoveryDecision
    ): RecoveryDecision {
        val now = System.currentTimeMillis()
        val lastRestartAtMs = runCatchingCancellable { heartbeatStore.lastProcessRestartMs() }
            .onFailure { debugLog.warn("Service", "Restart time unreadable: ${it.message}") }
            .getOrElse { now }
        val decision = repository.decideRecovery({ decide(it, lastRestartAtMs, now) }, RecoveryDecision::state)
        if (decision.action == RecoveryAction.RestartProcess) restartProcess(restartReason)
        return decision
    }

    private fun onBytes() {
        repository.updateRecovery(SessionRecoveryPolicy::onBytes)
    }

    /** Dongle attach or USB permission granted: forget the silent streak and search at full speed. */
    private fun onHeadUnitWake() {
        repository.updateRecovery(SessionRecoveryPolicy::onWake)
        wakeSearch(breakPause = true)
    }

    /**
     * Runtime SCREEN_ON (all devices): reset recovery, search at full speed, and reopen the session
     * if the device really suspended, or if a streaming session has gone quiet (soft probe).
     */
    private fun onScreenOn() {
        val suspended = suspendDetector.onScreenOn()
        val survivedSleep = sawScreenOff
        val now = System.currentTimeMillis()
        if (TripBoundary.startsOnScreenOn(suspended, screenOffAtMs, now)) {
            debugLog.info("Service", "New trip on SCREEN_ON: alert episodes reset")
            runCatching { alertCoordinator.onNewTrip() }
                .onFailure { debugLog.exception("Service", it, "alert new trip") }
        }
        screenOffAtMs = null
        monitoringHealthNotifier.onScreenOn(now)
        // Whatever fell due while the screen was off is presented now.
        runCatching { alertCoordinator.update() }
        serviceScope.launch { runCatchingCancellable { heartbeatStore.recordScreenOn(survivedSleep) } }
        val session = repository.activeSession()?.takeIf { !it.isClosed }
        val wakeSession = session?.let { WakeSession(it.streamsContinuously, it.silentForMs()) }
        val decision = repository.decideRecovery(
            { SessionRecoveryPolicy.onScreenOn(it, suspended, wakeSession) },
            WakeDecision::state
        )
        debugLog.info("Power", "SCREEN_ON — suspended=$suspended action=${decision.action}")
        wakeSearch(breakPause = true)
        if (decision.action == WakeAction.Reopen && session != null) {
            wakeClosedSession = session
            closeSessionAsync(session, if (suspended) "wake after suspend" else "wake: no data")
        }
    }

    /**
     * Wakes the dongle search at minimum backoff. [breakPause] (only where recovery was reset:
     * SCREEN_ON, attach, permission granted) also ends a running recovery pause.
     */
    private fun wakeSearch(breakPause: Boolean = false) {
        searchIntervalReset.set(true)
        searchWakes.incrementAndGet()
        if (breakPause) pauseBreaks.incrementAndGet()
        wakeBell.trySend(Unit)
    }

    /**
     * Kills this process so a stuck reader thread and its connection go with it; START_STICKY
     * brings the service back (the liveness alarm is the fallback). The policy limits how often.
     */
    private suspend fun restartProcess(reason: String) {
        val saved = runCatching { heartbeatStore.recordProcessRestart(reason) }
        if (saved.isFailure) {
            // Without the saved time the 30 min limit is gone and kills could loop: show the fault instead.
            debugLog.error("Service", "Restart time not saved (${saved.exceptionOrNull()?.message}) — not restarting")
            repository.updateRecovery { it.copy(fault = UsbFault.USB_STUCK) }
            return
        }
        debugLog.error("Service", "Restarting process: $reason")
        Process.killProcess(Process.myPid())
    }

    /** The in-memory diagnostics died with the old process; carry over why it was restarted. */
    private fun reportPreviousRestart() {
        serviceScope.launch {
            val atMs = runCatchingCancellable { heartbeatStore.lastProcessRestartMs() }.getOrNull() ?: return@launch
            if (System.currentTimeMillis() - atMs > RESTART_REPORT_WINDOW_MS) return@launch
            val reason = runCatchingCancellable { heartbeatStore.lastProcessRestartReason() }.getOrNull() ?: "unknown"
            debugLog.warn("Service", "Process was restarted ${(System.currentTimeMillis() - atMs) / 1000}s ago: $reason")
            serviceHealth.recordError("process restart: $reason")
        }
    }

    /**
     * Marks this run as started and checks whether the previous process was killed while the head
     * unit slept (FYT `killAppWhenSleep`): reported here and flagged for the Teyes checklist.
     * Blocking (one small read-and-write, bounded) so it lands before any screen event of this
     * process; on timeout the previous run is unknown and no verdict is made.
     */
    /** Records this run's start and returns what the previous run left (null if unreadable). */
    private fun checkPreviousRun(): PreviousRun? {
        val bootCount = currentBootCount()
        val previous = heartbeatStore.beginRunBlocking(bootCount) ?: return null
        if (!SleepKillDetector.killedDuringSleep(previous, bootCount)) return previous
        debugLog.warn("Service", "Previous process was killed during sleep (screen off at ${previous.lastScreenOffMs})")
        serviceHealth.recordError("killed during sleep")
        serviceScope.launch { runCatchingCancellable { heartbeatStore.recordKilledInSleep(System.currentTimeMillis()) } }
        return previous
    }

    private fun currentBootCount(): Int? =
        runCatching { Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT) }.getOrNull()

    /**
     * Waits [timeoutMs] or until [wakes] has moved past [since] (a snapshot the caller took before
     * the work this wait follows); bumps up to [since] are stale and ignored. Returns at once if a
     * bump already landed, or if [timeoutMs] is not positive.
     */
    private suspend fun awaitWake(timeoutMs: Long, wakes: AtomicLong, since: Long) {
        wakeBell.tryReceive() // a stale ring; a bump after `since` is still seen by the check below
        withTimeoutOrNull(timeoutMs) {
            while (wakes.get() == since) wakeBell.receive()
        }
    }

    /** Debug / settings: close the session and reopen the dongle unconditionally (or search now if none). */
    private fun reconnectUsb() {
        val session = repository.activeSession()
        if (session == null || session.isClosed) {
            wakeSearch()
            return
        }
        closeSessionAsync(session, "forced reconnect")
    }

    private fun onUsbDetached(deviceName: String?) {
        val session = repository.activeSession() ?: return
        if (deviceName == null || deviceName == session.deviceName) {
            closeSessionAsync(session, "detached")
        }
    }

    /** Makes the consumer loop end; the loop itself finishes the cleanup via closeSession(). */
    private fun closeSessionAsync(session: DongleSession, reason: String) {
        serviceScope.launch { session.close(reason) }
    }

    private fun keepCpuAwake() {
        wakeLock?.acquire(WAKE_LOCK_HOLD_MS)
    }

    private fun startUiUpdates() {
        uiJob?.cancel()
        uiJob = serviceScope.launch {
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
                uiRefresh.receiveAsFlow()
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
        val snapshot = runCatchingCancellable { widgetSnapshotBuilder.build(this) }.getOrNull()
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
        val content = persistentNotificationContent(snapshot)
        val now = SystemClock.elapsedRealtime()
        if (!notificationGate.shouldPost(content, now)) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIF_ID, buildPersistentNotification(content))
        notificationGate.posted(content, now)
    }

    private fun evaluateMonitoringHealth() {
        val connection = repository.connectionSnapshot()
        val blind = MonitoringHealthPolicy.isBlind(
            hasWheels = connection.hasData,
            hasLiveSession = connection.hasLiveSession,
            streamingWithoutFrames = connection.protocol?.streamsContinuously == true &&
                repository.isProtocolUnhealthy()
        )
        val due = monitoringHealthNotifier.evaluate(blind)
        val reason = repository.usbFault.value?.label(this)
        mainHandler.post { if (!destroyed) alertCoordinator.setMonitoringBlind(due, reason) }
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
        val pushed = runCatching { TpmsWidget.pushUpdate(this@TpmsMonitorService, snapshot) }.getOrDefault(false)
        // A failed push is retried on the next refresh.
        if (pushed) widgetGate.posted(snapshot, now)
    }

    private suspend fun updateFloatingOverlay(snapshot: WidgetSnapshot) {
        if (!settingsStore.floatingOverlayEnabled.value) {
            withContext(Dispatchers.Main) { floatingOverlayController.hide(this@TpmsMonitorService) }
            return
        }
        withContext(Dispatchers.Main) {
            floatingOverlayController.showOrUpdate(
                this@TpmsMonitorService,
                snapshot,
                settingsStore.floatingOverlayPosition.value
            )
        }
    }

    /**
     * Everything the persistent notification shows, also its re-post key. [snapshot] is the UI
     * refresh's; without one (first promotion, failed build) it is built here.
     */
    private fun persistentNotificationContent(snapshot: WidgetSnapshot?) = PersistentNotificationContent(
        snapshot = snapshot ?: widgetSnapshotBuilder.buildNow(this),
        // Coarse ages: exact seconds would change the text, and re-post it, every second.
        statusLine = repository.serviceStatusLine(coarse = true),
        faultLabel = repository.usbFault.value?.label(this),
        protocolUnhealthy = repository.isProtocolUnhealthy()
    )

    private fun buildPersistentNotification(
        content: PersistentNotificationContent = persistentNotificationContent(snapshot = null)
    ): Notification {
        val snapshot = content.snapshot
        val faultLabel = content.faultLabel
        val collapsed = WidgetRemoteViews.forNotificationCollapsed(this, snapshot)
        val expanded = WidgetRemoteViews.forNotificationExpanded(this, snapshot, content.statusLine)
        // Custom views hide the content text; the sub text stays visible in the notification header.
        val summary = buildString {
            append(WidgetRemoteViews.summaryLine(snapshot))
            faultLabel?.let { append(" · ").append(it) }
            if (content.protocolUnhealthy) {
                append(" · ")
                append(getString(R.string.notification_protocol_warn))
            }
        }

        return NotificationCompat.Builder(this, TpmsApplication.CHANNEL_STATUS)
            .setContentTitle(getString(R.string.notification_service_running))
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
                    this, 0,
                    Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .addAction(
                android.R.drawable.ic_menu_search,
                getString(R.string.notification_action_check),
                PendingIntent.getService(
                    this, 1,
                    Intent(this, TpmsMonitorService::class.java).apply { action = ACTION_CHECK_NOW },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .build()
    }

    /** What the persistent notification shows; equal contents look the same. */
    private data class PersistentNotificationContent(
        val snapshot: WidgetSnapshot,
        val statusLine: String,
        val faultLabel: String?,
        val protocolUnhealthy: Boolean
    )

    companion object {
        private const val TAG = "TpmsMonitorService"
        private const val NOTIF_ID = 1001
        private const val SEARCH_MIN_INTERVAL_MS = 1_000L
        private const val SEARCH_MAX_INTERVAL_MS = 5_000L
        private const val RESTART_REPORT_WINDOW_MS = 10 * 60_000L
        private const val UI_MIN_INTERVAL_MS = 1_000L
        private const val UI_TICK_MS = 30_000L
        /**
         * Each beat is a disk write. Beats come only from a UI refresh, so the real gap is 25–30 s (an
         * idle service refreshes on the 30 s UI tick): three beats still fit in
         * MonitoringHealthPolicy.SERVICE_HEARTBEAT_STALE_MS (90 s).
         */
        private const val HEARTBEAT_INTERVAL_MS = 25_000L
        private const val WIDGET_REPUSH_MS = 60_000L
        /** An unchanged persistent notification is still re-posted this often. */
        private const val NOTIFICATION_REPOST_MS = 60_000L
        private const val WAKE_LOCK_HOLD_MS = 5_000L

        const val ACTION_MUTE = "com.tpms.app.action.MUTE"
        const val ACTION_ACKNOWLEDGE = "com.tpms.app.action.ACKNOWLEDGE"
        const val ACTION_STOP = "com.tpms.app.action.STOP"
        const val ACTION_CHECK_NOW = "com.tpms.app.action.CHECK_NOW"
        const val ACTION_RECONNECT_USB = "com.tpms.app.action.RECONNECT_USB"
        const val ACTION_USB_DETACHED = "com.tpms.app.action.USB_DETACHED"
        const val EXTRA_DEVICE_NAME = "com.tpms.app.extra.DEVICE_NAME"
        const val EXTRA_DEVICE_ATTACHED = "com.tpms.app.extra.DEVICE_ATTACHED"
        private const val EXTRA_USER_START = "com.tpms.app.extra.USER_START"
        private const val EXTRA_WIDGETS_DRAWN = "com.tpms.app.extra.WIDGETS_DRAWN"

        /**
         * Ensure the service runs; false when the system refused the start. [userInitiated] (app opened, FrontApp, widget tap, onboarding)
         * also wakes the dongle search at full speed; recovery and a running recovery pause are kept.
         * [widgetsDrawn]: a widget provider has just pushed its own snapshot (persisted or offline),
         * which the service's widget push gate does not know; a running service redraws the widgets
         * from its live snapshot on the next UI refresh. Carried by the start the provider makes
         * anyway, so the widget code needs no other link to the service.
         */
        fun start(context: Context, userInitiated: Boolean = false, widgetsDrawn: Boolean = false): Boolean {
            val intent = Intent(context, TpmsMonitorService::class.java)
            if (userInitiated) intent.putExtra(EXTRA_USER_START, true)
            if (widgetsDrawn) intent.putExtra(EXTRA_WIDGETS_DRAWN, true)
            return startForegroundSafely(context, intent)
        }

        /**
         * Wake an already-running service: search for the dongle now and refresh outputs.
         * [deviceAttached] (attach, permission granted) also resets the silent-dongle streak and
         * ends a running recovery pause (see SessionRecoveryPolicy); without it the pause is kept.
         */
        fun wake(context: Context, deviceAttached: Boolean = false) {
            val intent = Intent(context, TpmsMonitorService::class.java).apply {
                action = ACTION_CHECK_NOW
                putExtra(EXTRA_DEVICE_ATTACHED, deviceAttached)
            }
            startForegroundSafely(context, intent)
        }

        /** Close the dongle session and reopen it unconditionally (debug / settings). */
        fun reconnectUsb(context: Context) {
            val intent = Intent(context, TpmsMonitorService::class.java).apply { action = ACTION_RECONNECT_USB }
            startForegroundSafely(context, intent)
        }

        /**
         * Background starts can be refused on API 31+; the liveness alarm retries later.
         * Returns false when the system refused the start.
         */
        private fun startForegroundSafely(context: Context, intent: Intent): Boolean = try {
            context.startForegroundService(intent)
            true
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Foreground start refused: ${e.message}")
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TpmsMonitorService::class.java))
        }
    }
}

/** [runCatching] for coroutines: failures are caught, cancellation is rethrown. */
private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
