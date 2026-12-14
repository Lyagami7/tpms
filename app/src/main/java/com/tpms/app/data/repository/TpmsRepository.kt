package com.tpms.app.data.repository

import android.hardware.usb.UsbDevice
import com.tpms.app.data.db.SensorDao
import com.tpms.app.data.db.SensorReading
import com.tpms.app.data.diagnostics.DiagnosticsExporter
import com.tpms.app.data.diagnostics.ServiceHealth
import com.tpms.app.data.diagnostics.UiBreadcrumbs
import com.tpms.app.data.persistence.LastKnownSnapshotStore
import com.tpms.app.data.usb.DecodeSettings
import com.tpms.app.data.usb.DongleDetector
import com.tpms.app.data.usb.DongleSession
import com.tpms.app.data.usb.FrameDecoder
import com.tpms.app.data.usb.ReadingConfirmationFilter
import com.tpms.app.data.usb.UsbConnection
import com.tpms.app.data.usb.UsbDebugLog
import com.tpms.app.data.usb.UsbDeviceInfo
import com.tpms.app.data.usb.UsbLink
import com.tpms.app.data.usb.protocol.Aa55AuxFrame
import com.tpms.app.data.usb.protocol.Aa55EmptySlots
import com.tpms.app.data.usb.toHexPreview
import com.tpms.app.data.settings.SettingsStore
import com.tpms.app.domain.AlertRank
import com.tpms.app.domain.AlertTracker
import com.tpms.app.domain.CoarseAge
import com.tpms.app.domain.ConnectionHealthPolicy
import com.tpms.app.domain.HistoryThrottle
import com.tpms.app.domain.PressureCalibration
import com.tpms.app.domain.PressureTemperature
import com.tpms.app.domain.ReceptionStats
import com.tpms.app.domain.RecoveryState
import com.tpms.app.domain.SensorFreshness
import com.tpms.app.domain.SessionOutcome
import com.tpms.app.domain.SlowLeak
import com.tpms.app.domain.SpikeGuard
import com.tpms.app.domain.UsbFault
import com.tpms.app.domain.UsbPermissionPolicy
import com.tpms.app.domain.UsbPermissionState
import com.tpms.app.domain.WheelAssignment
import com.tpms.app.domain.WheelCrossCheck
import com.tpms.app.domain.WheelCrossCheck.raise
import com.tpms.app.domain.WheelLayout
import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.DongleProtocol
import com.tpms.app.domain.model.TireSensor
import com.tpms.app.domain.model.TpmsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TpmsRepository @Inject constructor(
    private val usbConnection: UsbConnection,
    private val dongleDetector: DongleDetector,
    private val sensorDao: SensorDao,
    private val settingsStore: SettingsStore,
    private val debugLog: UsbDebugLog,
    private val diagnosticsExporter: DiagnosticsExporter,
    private val uiBreadcrumbs: UiBreadcrumbs,
    private val serviceHealth: ServiceHealth,
    private val lastKnownSnapshotStore: LastKnownSnapshotStore
) {
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<TpmsState>(TpmsState.Disconnected)
    val state = _state.asStateFlow()

    /**
     * USB problem the user has to act on, shown in the header and the persistent notification:
     * the recovery fault and the permission fault merged by [UsbPermissionPolicy.publishedFault].
     */
    private val _usbFault = MutableStateFlow<UsbFault?>(null)
    val usbFault = _usbFault.asStateFlow()

    /**
     * Stuck readers and silent sessions seen by this process; outlives a service instance.
     * Written only through [updateRecovery] / [decideRecovery] (atomic: loop thread and main thread race).
     */
    private val _recovery = MutableStateFlow(RecoveryState())
    val recovery: RecoveryState get() = _recovery.value

    /**
     * USB permission of the dongle in the device list (auto-request bookkeeping + NO_PERMISSION).
     * Not recovery state: written only through [decideUsbPermission] (service loop, receivers, UI).
     */
    private val _usbPermission = MutableStateFlow(UsbPermissionState())
    val usbPermission: UsbPermissionState get() = _usbPermission.value

    /**
     * Last confirmed reading (alert applied) of every sensor that passed the decoder, by id, whether
     * or not it sits on a wheel: input of [WheelAssignment] and of the wheel-mapping UI / diagnostics.
     * Bounded by [WheelAssignment.retainSeen] (old sensors off the wheels and unmapped are dropped),
     * applied only when a live reading arrives — never on snapshot restore or a settings change.
     * Written only under [wheelsLock], together with [wheels].
     */
    private val _seenSensors = MutableStateFlow<Map<String, TireSensor>>(emptyMap())
    val seenSensors = _seenSensors.asStateFlow()

    /**
     * Wheels: slot label → the seen sensor [WheelAssignment.assign] places there (wheel mapping, spare
     * toggle, AA55 empty slots), in slot order; empty slots are absent. The single published placement:
     * main screen, widgets, notification, overlay, settings and diagnostics read it, none re-derives it.
     * Only these sensors drive the state, alerts, history and the last-known snapshot.
     * Re-derived on every reading and on every change of its inputs.
     */
    private val _wheels = MutableStateFlow<Map<String, TireSensor>>(emptyMap())
    val wheels = _wheels.asStateFlow()

    /**
     * Wheel labels the AA55 receiver reported as empty in its answer (`09`) to the ID query `0x07`;
     * reset when a session opens (the query is re-sent on open).
     */
    private val _aa55EmptySlots = MutableStateFlow<Set<String>>(emptySet())
    val aa55EmptySlots = _aa55EmptySlots.asStateFlow()

    /** Alert history per sensor id (seen sensors only, see [recomputeWheelsLocked]): survives session reopen. */
    private val alertTracker = AlertTracker()

    /** Which wheel readings reach the history database (value or alert changed, else ≤ 1 / min). Under [wheelsLock]. */
    private val historyThrottle = HistoryThrottle()

    /** Far jumps of AA55/Deelife readings wait for confirmation; spikes mark a sensor faulty. Reset per session. Under [wheelsLock]. */
    private val spikeGuard = SpikeGuard()

    /**
     * Heard times per seen sensor (→ intervalMs), this session's arrival gaps (acknowledged AA55
     * receiver that stopped repeating) and per-wheel frame counts for the log. Under [wheelsLock].
     */
    private val receptionStats = ReceptionStats()

    /** Slow leaks found by the last check: sensor id → its pressure (reference temperature) then. Under [wheelsLock]. */
    private val slowLeaks = HashMap<String, Float>()

    /** The session whose slow-leak check has run (once per session). Under [wheelsLock]. */
    private var slowLeakCheckedFor: DongleSession? = null

    /** Latest snapshot write (empty wheels = clear); conflated, written by one collector in order. */
    private val snapshotWrites = MutableStateFlow<SnapshotWrite?>(null)
    @Volatile
    private var activeSession: DongleSession? = null

    @Volatile
    private var lastFrameAtMs: Long = 0L

    /** Wall time of the last history prune; 0 = not yet in this process, so the first insert prunes. */
    @Volatile
    private var lastHistoryPruneAtMs: Long = 0L

    @Volatile
    private var lastValidFrameAtMs: Long = 0L

    @Volatile
    private var dongleOpenedAtMs: Long = 0L

    @Volatile
    private var isReconnecting: Boolean = false

    @Volatile
    private var disconnectedSinceMs: Long? = null

    @Volatile
    private var restoredFromSnapshot: Boolean = false

    /**
     * Protocol of the current or most recent session; kept after the session closes so HID wheels stay
     * stale-aware while reconnecting. Null until the first session of this process opens.
     */
    @Volatile
    private var lastSessionProtocol: DongleProtocol? = null

    /**
     * When the shown data was last confirmed by a valid frame; survives session close (unlike
     * [lastValidFrameAtMs]). After a snapshot restore it is the newest restored reading.
     */
    @Volatile
    private var lastLiveDataAtMs: Long = 0L

    /**
     * Guards the seen sensors, [wheels] and the state they produce. Readings (reader thread),
     * settings changes (IO), the cross-check and the snapshot restore all re-place the wheels under
     * it; alerts are presented from [wheels] by the alert coordinator. The restore's "still empty"
     * and "no session" checks hold while it publishes. Never held across a suspension point.
     */
    private val wheelsLock = Any()

    /**
     * Innermost lock: only [updateState] takes it, and takes no other lock inside. Declared before
     * `init`, whose coroutines may already publish a state.
     */
    private val stateLock = Any()

    init {
        repoScope.launch {
            settingsStore.awaitLoaded()
            restoreLastKnownIfNeeded()
        }
        repoScope.launch {
            // Mapping and spare toggle re-place the wheels at once, from the last readings.
            combine(settingsStore.wheelMapping, settingsStore.showSpareWheel) { _, _ -> }
                .collect { republishWheels("settings changed") }
        }
        repoScope.launch {
            snapshotWrites.filterNotNull().collect { write ->
                val written = runCatching {
                    if (write.wheels.isEmpty()) {
                        lastKnownSnapshotStore.clear()
                    } else {
                        lastKnownSnapshotStore.save(write.wheels, write.protocol, write.savedAtMs)
                    }
                }.onFailure { debugLog.warn("Repository", "Snapshot write failed: ${it.message}") }.isSuccess
                // Each write rewrites a file: a streaming receiver would otherwise write every few
                // seconds. After a successful write, steady repeats (same wheels, same alerts) wait up
                // to SNAPSHOT_MIN_INTERVAL_MS and only the newest of them is written. A clear (no wheel
                // left) or a change of the wheels' sensors or alerts is written at once: FYT may kill
                // the process right after ACC off. After a failed write the next request is tried at once.
                if (written && write.wheels.isNotEmpty()) {
                    val key = write.alertKey()
                    withTimeoutOrNull(SNAPSHOT_MIN_INTERVAL_MS) {
                        snapshotWrites.first { it != null && (it.wheels.isEmpty() || it.alertKey() != key) }
                    }
                }
            }
        }
    }

    private suspend fun restoreLastKnownIfNeeded() {
        if (_seenSensors.value.isNotEmpty()) return
        val restored = lastKnownSnapshotStore.load() ?: return
        // Snapshots from older versions may hold sensors from corrupted frames (SENSOR_XX).
        val wheelLabels = WheelLayout.allSlots(showSpareWheel = true)
        val filtered = restored.filterValues { it.label.isBlank() || it.label in wheelLabels }
        if (filtered.isEmpty()) return
        val restoredProtocol = lastKnownSnapshotStore.protocol()
        val applied = synchronized(wheelsLock) {
            // Live frames may have filled the sensors while the snapshot was loading: they win.
            if (_seenSensors.value.isNotEmpty()) return@synchronized false
            // Flags before the sensors, so a reader never sees restored sensors without them.
            restoredFromSnapshot = true
            if (lastSessionProtocol == null) lastSessionProtocol = restoredProtocol
            if (lastLiveDataAtMs <= 0L) lastLiveDataAtMs = filtered.values.maxOf { it.timestamp }
            _seenSensors.value = filtered
            recomputeWheelsLocked()
            // A session opened (or reconnecting) meanwhile owns the state (Connecting); else Disconnected.
            if (activeSession == null && !isReconnecting) updateState(TpmsState.Disconnected)
            true
        }
        if (!applied) {
            debugLog.info("Repository", "Snapshot restore skipped: live data arrived first")
            return
        }
        debugLog.info(
            "Repository",
            "Restored ${filtered.size} sensors from last-known snapshot (${restoredProtocol?.displayName ?: "protocol unknown"})"
        )
    }

    fun findDongle(): UsbDevice? = usbConnection.findDongle(dongleDetector)

    private fun isUsbConnected(): Boolean = activeSession?.isClosed == false

    fun disconnectedSinceMs(): Long? = disconnectedSinceMs

    /** Inputs for the connection-based "data outdated" rule. */
    fun connectionSnapshot(): SensorFreshness.ConnectionSnapshot {
        val session = activeSession
        return SensorFreshness.ConnectionSnapshot(
            hasData = _wheels.value.isNotEmpty(),
            hasLiveSession = hasLiveSession(session),
            protocol = session?.protocol,
            sessionOpenedAtMs = dongleOpenedAtMs,
            lastValidFrameAtMs = lastValidFrameAtMs
        )
    }

    /** The shown data comes from an open session (not restored, not reconnecting). */
    private fun hasLiveSession(session: DongleSession? = activeSession): Boolean =
        session != null && !session.isClosed && !isReconnecting && !restoredFromSnapshot

    /**
     * "Data outdated" for the header and widget: judged by the connection; never true while no
     * sensor is shown (see [SensorFreshness.isDataStale]).
     */
    fun isDataStale(now: Long = System.currentTimeMillis()): Boolean =
        SensorFreshness.isDataStale(connectionSnapshot(), now)

    /**
     * Seconds since the shown data was last confirmed by a valid frame (any session), for the "N min"
     * next to "data outdated"; null when no data was ever received or restored.
     */
    fun dataAgeSec(now: Long = System.currentTimeMillis()): Long? {
        val at = lastLiveDataAtMs
        if (at <= 0L) return null
        return (now - at).coerceAtLeast(0L) / 1000
    }

    /** Protocol for per-wheel staleness ([SensorFreshness.isWheelStale]): live session, else the last one. */
    fun wheelFreshnessProtocol(): DongleProtocol? = activeSession?.protocol ?: lastSessionProtocol

    fun isProtocolUnhealthy(now: Long = System.currentTimeMillis()): Boolean =
        ConnectionHealthPolicy.isProtocolUnhealthy(
            dongleOpenedAtMs = dongleOpenedAtMs,
            lastValidFrameAtMs = lastValidFrameAtMs,
            now = now
        )

    fun shouldReconnectStaleFrame(now: Long = System.currentTimeMillis()): Boolean =
        ConnectionHealthPolicy.shouldReconnectStaleFrame(
            isUsbConnected = isUsbConnected(),
            dongleOpenedAtMs = dongleOpenedAtMs,
            lastValidFrameAtMs = lastValidFrameAtMs,
            staleThresholdMs = settingsStore.staleFrameTimeoutMs.value,
            lastBytesAtMs = lastFrameAtMs,
            now = now
        )

    fun scanUsbDevices(): String = buildString {
        val devices = usbConnection.listAllDevices()
        appendLine("USB devices attached: ${devices.size}")
        appendLine()
        if (devices.isEmpty()) {
            appendLine("No USB devices found.")
            appendLine("Check cable, OTG/host port, and that the dongle LED is on.")
        }
        devices.forEach { device ->
            try {
                appendLine("─── ${UsbDeviceInfo.shortLabel(device)} ───")
                append(UsbDeviceInfo.describe(device))
                appendLine("  Permission: ${if (hasUsbPermission(device)) "GRANTED" else "NOT GRANTED"}")
                appendLine("  Supported: ${dongleDetector.isSupportedDongle(device)}")
                appendLine("  Reason: ${dongleDetector.rejectionReason(device)}")
            } catch (e: Exception) {
                appendLine("─── (device unreadable) ───")
                appendLine("  Error: ${e.message}")
            }
            appendLine()
        }
        val selected = findDongle()
        appendLine("Selected dongle: ${selected?.let { UsbDeviceInfo.shortLabel(it) } ?: "none"}")
        appendLine("Active protocol: ${activeProtocol()?.displayName ?: "none"}")
        appendLine("Open session: ${activeSession?.let { "${it.deviceName} (${it.vidPid})" } ?: "none"}")
    }

    fun debugLogEntries() = debugLog.entries

    fun clearDebugLog() = debugLog.clear()

    fun exportDebugLog(): String = buildString {
        appendLine(scanUsbDevices())
        appendLine("--- Event log ---")
        append(debugLog.eventsText())
    }

    fun exportFullReport(): String = diagnosticsExporter.exportFullReport(
        tpmsState = _state.value,
        wheels = _wheels.value,
        seenSensors = _seenSensors.value,
        aa55EmptySlots = _aa55EmptySlots.value,
        wheelMapping = settingsStore.wheelMapping.value,
        pressureOffsets = settingsStore.pressureOffsets.value,
        showSpareWheel = settingsStore.showSpareWheel.value,
        settingsUiMode = settingsStore.settingsUiMode.value,
        pressureUnit = settingsStore.pressureUnit.value,
        usbScan = scanUsbDevices(),
        serviceStatusLine = serviceStatusLine(),
        serviceHealth = serviceHealth
    )

    /**
     * One-line service status for the diagnostic report (exact ages) and, [coarse], for the
     * persistent notification: ages as [CoarseAge] and no poll count, so the line changes only every
     * ten seconds or more and the notification is not re-posted every second.
     */
    fun serviceStatusLine(coarse: Boolean = false): String {
        val protocol = activeProtocol()?.displayName ?: "no protocol"
        val dongle = activeSession?.vidPid ?: "no dongle"
        fun age(seconds: Long): String = if (coarse) CoarseAge.format(seconds) else "${seconds}s"
        val frameAge = ageSeconds(lastFrameAtMs)?.let { "${age(it)} ago" } ?: "never"
        val validAge = ageSeconds(lastValidFrameAtMs)?.let { "${age(it)} ago" } ?: "never"
        val stateLabel = when (_state.value) {
            is TpmsState.Disconnected -> if (isReconnecting) "reconnecting" else "disconnected"
            is TpmsState.Connecting -> "connecting"
            is TpmsState.Connected -> "connected"
            is TpmsState.Alert -> "alert"
        }
        val protocolWarn = if (isProtocolUnhealthy()) " protocol_warn" else ""
        val health = serviceHealth.healthLine(
            frameAgeSec = ageSeconds(lastValidFrameAtMs),
            isReconnecting = isReconnecting,
            protocolUnhealthy = isProtocolUnhealthy(),
            coarse = coarse
        )
        return "$stateLabel · $protocol · $dongle · frame $frameAge · valid $validAge$protocolWarn · screen ${uiBreadcrumbs.lastScreen} · $health"
    }

    /** Atomically replaces the recovery state with [transform] of it; [transform] must be pure (it may be retried). */
    fun updateRecovery(transform: (RecoveryState) -> RecoveryState): RecoveryState =
        decideRecovery(transform) { it }

    /**
     * Atomically applies the pure [decide] to the current recovery state and stores [stateOf] its
     * result. [decide] is retried if another writer got in first, so the returned decision is always
     * the one computed from the state it replaced.
     */
    fun <D> decideRecovery(decide: (RecoveryState) -> D, stateOf: (D) -> RecoveryState): D {
        while (true) {
            val current = _recovery.value
            val decision = decide(current)
            val next = stateOf(decision)
            if (_recovery.compareAndSet(current, next)) {
                publishUsbFault()
                return decision
            }
        }
    }

    /**
     * Atomically applies the pure [decide] to the current USB permission state and stores [stateOf]
     * its result; retried like [decideRecovery], so each request decision is made exactly once.
     */
    fun <D> decideUsbPermission(decide: (UsbPermissionState) -> D, stateOf: (D) -> UsbPermissionState): D {
        while (true) {
            val current = _usbPermission.value
            val decision = decide(current)
            if (_usbPermission.compareAndSet(current, stateOf(decision))) {
                publishUsbFault()
                return decision
            }
        }
    }

    /**
     * Brings [usbFault] in line with the current recovery and permission state. Loops until they
     * agree, so a writer that publishes after a newer write still ends on the newest fault, not its own.
     */
    private fun publishUsbFault() {
        while (true) {
            val fault = UsbPermissionPolicy.publishedFault(_recovery.value.fault, _usbPermission.value.fault)
            val published = _usbFault.value
            if (published == fault) return
            if (_usbFault.compareAndSet(published, fault)) {
                fault?.let { debugLog.warn("Repository", "USB fault: $it") }
            }
        }
    }

    /** Seconds since [atMs]; null when it is not set (0). */
    private fun ageSeconds(atMs: Long): Long? =
        if (atMs <= 0L) null else (System.currentTimeMillis() - atMs) / 1000

    fun hasUsbPermission(device: UsbDevice): Boolean = usbConnection.hasPermission(device)

    private fun activeProtocol(): DongleProtocol? = activeSession?.protocol

    fun activeSession(): DongleSession? = activeSession

    /**
     * Opens [device] and starts its reader. Returns null if it could not be opened. When a session
     * was already built but the open failed after it and its reader could not be stopped,
     * [onReaderStuck] gets that session's outcome before null is returned, so the caller can count
     * it like any session that ended with a stuck reader.
     */
    fun openSession(device: UsbDevice, onReaderStuck: (SessionOutcome) -> Unit = {}): DongleSession? {
        var link: UsbLink? = null
        var session: DongleSession? = null
        return try {
            val protocol = dongleDetector.resolve(device, settingsStore.dongleProtocolMode.value)
            val opened = usbConnection.open(device, protocol) ?: run {
                debugLog.error("Repository", "Failed to open dongle ${UsbDeviceInfo.vidPid(device)}")
                return null
            }
            link = opened
            // Experiment: acknowledged AA55 frames may stop repeating, so one frame = one transmission.
            val ack = settingsStore.aa55AckFrames.value && protocol.streamsContinuously
            val confirmation = if (ack) ReadingConfirmationFilter.forHid() else FrameDecoder.defaultConfirmation(protocol)
            val created = DongleSession(opened, FrameDecoder(protocol, confirmation), debugLog, ackFrames = ack)
            session = created
            dongleOpenedAtMs = created.openedAtMs
            lastFrameAtMs = 0L
            lastValidFrameAtMs = 0L
            activeSession = created
            resetAa55EmptySlots()
            created.start()
            // Under the lock so a concurrent snapshot restore cannot overwrite Connecting with Disconnected
            // or the live protocol with the snapshot's.
            // Skipped when the session was already closed meanwhile (service stopped during the open).
            synchronized(wheelsLock) {
                if (activeSession === created) {
                    lastSessionProtocol = protocol
                    isReconnecting = false
                    spikeGuard.reset()
                    receptionStats.startSession(created.openedAtMs)
                    updateState(TpmsState.Connecting(attempt = 0))
                }
            }
            if (ack) debugLog.info("Repository", "AA55 frame acknowledgements on (experiment)")
            debugLog.info("Repository", "Session opened: ${opened.deviceName} (${opened.vidPid}) as ${protocol.displayName}")
            created
        } catch (e: Exception) {
            debugLog.error("Repository", "openSession crashed: ${e.message}")
            serviceHealth.recordError("openSession: ${e.message}")
            // Nothing half-opened stays behind. A built session is closed (its close releases and
            // closes the link once its reader is gone) and, if already published, unpublished so it
            // cannot pass for live; a link opened before the session was built is released and closed
            // here.
            val half = session
            if (half != null) {
                val stopped = runCatching { half.close("open failed") }.getOrDefault(false)
                if (!stopped) {
                    debugLog.error("Repository", "openSession: reader of the failed session is stuck")
                    serviceHealth.recordError("openSession: reader stuck after open failed")
                }
                if (activeSession === half) {
                    activeSession = null
                    dongleOpenedAtMs = 0L
                }
                if (!stopped) {
                    runCatching { onReaderStuck(SessionOutcome(receivedBytes = half.hasReceivedBytes, readerStopped = false)) }
                        .onFailure { debugLog.warn("Repository", "openSession: stuck reader callback failed: ${it.message}") }
                }
            } else {
                link?.let { orphan ->
                    runCatching { orphan.releaseInterfaces() }
                    runCatching { orphan.close() }
                }
            }
            null
        }
    }

    /**
     * Single consumer of [session]: decodes its chunks into sensor updates until the session dies.
     * Returns why it ended (reader stopped, silence, stale frames or device gone). Throws
     * [CancellationException] once its coroutine is cancelled, also while chunks keep arriving.
     */
    suspend fun consume(session: DongleSession, onIteration: () -> Unit = {}): String {
        var presenceCheckedAtMs = 0L
        var crossCheckedAtMs = 0L
        while (true) {
            // Receiving a buffered chunk does not suspend, so it would not notice a cancellation.
            currentCoroutineContext().ensureActive()
            val chunk = session.receive(RECEIVE_TICK_MS)
            serviceHealth.recordPollStart()
            try {
                if (chunk != null) handleChunk(session, chunk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                debugLog.warn("Repository", "handleChunk failed: ${e.message}")
                serviceHealth.recordError("handleChunk: ${e.message}")
            } finally {
                serviceHealth.recordPollCompleted()
            }
            onIteration()

            val checkNow = System.currentTimeMillis()
            if (checkNow - crossCheckedAtMs >= CROSS_CHECK_INTERVAL_MS) {
                crossCheckedAtMs = checkNow
                crossCheckWheels(session, checkNow)
            }
            logFrameStatsIfDue(session, checkNow)

            session.closeReason?.let { return it }
            // An acknowledged receiver may only speak when a sensor transmits: no silence limit.
            if (session.streamsContinuously && !session.ackFrames &&
                session.silentForMs() > settingsStore.silenceTimeoutMs.value
            ) {
                return "silence ${session.silentForMs() / 1000}s"
            }
            if (shouldReconnectStaleFrame()) {
                serviceHealth.recordStaleReconnect()
                return "no valid frame"
            }
            val now = System.currentTimeMillis()
            if (now - presenceCheckedAtMs >= RECEIVE_TICK_MS) {
                presenceCheckedAtMs = now
                if (!usbConnection.isDevicePresent(session.deviceName)) return "device gone"
            }
        }
    }

    /**
     * Closes [session]; with [keepSensors] the last readings stay visible while reconnecting.
     * Returns false if its reader thread could not be stopped. Safe to call twice and from two
     * threads: only the active session moves the state to reconnecting; without [keepSensors]
     * (monitoring stopped) the wheels are cleared unless another session is active.
     */
    fun closeSession(session: DongleSession, reason: String, keepSensors: Boolean = true): Boolean {
        debugLog.info("Repository", "Closing session ${session.deviceName}: $reason")
        val stopped = session.close(reason)
        val reconnecting = synchronized(wheelsLock) {
            val wasActive = activeSession === session
            if (wasActive) {
                activeSession = null
                dongleOpenedAtMs = 0L
                lastFrameAtMs = 0L
                lastValidFrameAtMs = 0L
            }
            when {
                keepSensors -> {
                    if (wasActive) {
                        isReconnecting = true
                        updateState(TpmsState.Connecting(attempt = 0))
                    }
                    wasActive
                }
                activeSession != null -> false
                else -> {
                    clearSensorsLocked()
                    false
                }
            }
        }
        if (reconnecting) serviceHealth.recordReconnect()
        return stopped
    }

    /** Monitoring stopped: forgets every sensor and its memory, publishes Disconnected. Caller holds [wheelsLock]. */
    private fun clearSensorsLocked() {
        alertTracker.clear()
        // Per-sensor memory goes with the sensors it describes.
        receptionStats.forgetSensors()
        historyThrottle.retain(emptySet())
        slowLeaks.clear()
        _seenSensors.value = emptyMap()
        _aa55EmptySlots.value = emptySet()
        _wheels.value = emptyMap()
        restoredFromSnapshot = false
        lastLiveDataAtMs = 0L
        isReconnecting = false
        updateState(TpmsState.Disconnected)
    }

    /** Called from the session loop, the reader path and the restore: [stateLock] keeps the state and its disconnect time in step. */
    fun updateState(state: TpmsState) = synchronized(stateLock) {
        val wasDisconnected = _state.value is TpmsState.Disconnected
        val isDisconnected = state is TpmsState.Disconnected
        if (isDisconnected && !wasDisconnected) {
            disconnectedSinceMs = System.currentTimeMillis()
        } else if (!isDisconnected) {
            disconnectedSinceMs = null
        }
        _state.value = state
    }

    private suspend fun handleChunk(session: DongleSession, raw: ByteArray) {
        val timestamp = System.currentTimeMillis()
        // A session closed meanwhile no longer owns the connection's frame times.
        val active = activeSession === session
        if (active) lastFrameAtMs = timestamp
        debugLog.raw(RAW_TAG, "${session.protocol.displayName} ${raw.toHexPreview()}")
        val result = session.decoder.decode(
            raw,
            timestamp,
            DecodeSettings(minLiveWheelPressureKpa = settingsStore.minLiveWheelPressureKpa.value)
        )
        if (session.ackFrames && result.tireFrames > 0) {
            session.decoder.ackFrame()?.let { ack -> repeat(result.tireFrames) { session.send(ack) } }
        }
        result.auxFrames.forEach { logAuxFrame(it) }
        result.auxFrames.filterIsInstance<Aa55AuxFrame.SensorId>()
            .takeIf { it.isNotEmpty() }
            ?.let { applyAa55SlotIds(session, it) }
        if (result.sensors.isNotEmpty()) {
            // Intentional: any valid frame keeps the connection fresh, on a wheel or not (connection health, ticket 10).
            if (active) lastValidFrameAtMs = timestamp
            debugLog.frame(
                "Repository",
                result.sensors.distinctBy { it.id }.joinToString { sensorSummary(it) }
            )
        }
        result.sensors.forEach { applySensorUpdate(session, it) }
    }

    private fun logAuxFrame(frame: Aa55AuxFrame) {
        when (frame) {
            is Aa55AuxFrame.SensorId ->
                debugLog.usb(RAW_TAG, "Sensor ID ${frame.slot}: ${frame.sensorId ?: "empty slot"}")
            is Aa55AuxFrame.Other ->
                debugLog.raw(RAW_TAG, "Receiver frame ${frame.kind}: ${frame.hex}")
        }
    }

    /** Places [reading] of [session]; a no-op once the session is no longer the active one (closed meanwhile). */
    private suspend fun applySensorUpdate(session: DongleSession, reading: TireSensor) {
        try {
            val toWrite = synchronized(wheelsLock) {
                if (activeSession !== session) return
                placeReadingLocked(reading)?.takeIf { historyThrottle.shouldWrite(it) }
            } ?: return
            try {
                sensorDao.insert(toWrite.toReading())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                debugLog.warn("Repository", "DB insert failed: ${e.message}")
            }
            pruneHistoryIfDue()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog.warn("Repository", "applySensorUpdate failed: ${e.message}")
        }
    }

    /** Keeps [SensorDao] bounded: drops readings older than [HISTORY_RETENTION_MS], at most once per [HISTORY_PRUNE_INTERVAL_MS]. */
    private suspend fun pruneHistoryIfDue() {
        val now = System.currentTimeMillis()
        if (now - lastHistoryPruneAtMs in 0 until HISTORY_PRUNE_INTERVAL_MS) return
        lastHistoryPruneAtMs = now
        try {
            sensorDao.deleteOlderThan(now - HISTORY_RETENTION_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog.warn("Repository", "DB prune failed: ${e.message}")
        }
    }

    /**
     * Records [reading] among the seen sensors, re-places the wheels and, if it sits on one, emits
     * the state and a snapshot write. Returns the reading with its alert
     * applied when it is on a wheel, else null. Caller holds [wheelsLock].
     */
    private fun placeReadingLocked(reading: TireSensor): TireSensor? {
        val previous = _seenSensors.value[reading.id]
        val streaming = streamingNow()
        receptionStats.recordArrival(reading.id, reading.timestamp)
        // Calibration first: limits, alerts, history and the snapshot all see the corrected pressure.
        val calibrated = PressureCalibration.apply(reading, settingsStore.pressureOffsets.value[reading.id] ?: 0f)
        // A repeating receiver repeats a bad transmission too: a far jump waits for confirmation.
        val confirmed = if (streaming) spikeGuard.offer(calibrated, previous) ?: return null else calibrated
        val valueSinceMs = valueSince(confirmed, previous)
        val heard = !streaming || valueSinceMs == confirmed.timestamp
        receptionStats.countFrame(confirmed.label.ifBlank { confirmed.id }, changed = valueSinceMs == confirmed.timestamp)
        val corrected = confirmed.copy(
            valueSinceMs = valueSinceMs,
            intervalMs = receptionStats.heardInterval(confirmed.id, confirmed.timestamp, heard)
        )
        // Memory for every seen sensor, so one placed later by a settings change shows its alert.
        val own = alertTracker.apply(corrected, settingsStore.thresholds.value)
        val sensor = sessionAlertsLocked(crossCheckLocked(own, previous, streaming, own.timestamp))
        _seenSensors.update { it + (sensor.id to sensor) }
        recomputeWheelsLocked(pruneAt = sensor.timestamp)
        val afterIds = _wheels.value.values.mapTo(HashSet()) { it.id }
        // A sensor off the wheels only waits for a mapping: no state, alert, history or snapshot.
        if (sensor.id !in afterIds) return null
        checkSlowLeaksOnceLocked()
        // Live data ends the snapshot state atomically with publishing the reading (see wheelsLock).
        restoredFromSnapshot = false
        lastLiveDataAtMs = sensor.timestamp
        refreshConnectionStateLocked(sensor.timestamp)
        requestSnapshotWriteLocked()
        return sensor
    }

    /** Since when [reading]'s value is unchanged, carried over from [previous] while it stays the same. */
    private fun valueSince(reading: TireSensor, previous: TireSensor?): Long {
        if (previous == null) return reading.timestamp
        val same = previous.rawPressureKpa == reading.rawPressureKpa &&
            previous.temperatureCelsius == reading.temperatureCelsius &&
            previous.flags == reading.flags
        return if (same) previous.valueSinceMs.takeIf { it > 0L } ?: previous.timestamp else reading.timestamp
    }

    /**
     * The shown values come from a receiver that repeats its slot cache (AA55/Deelife): a sensor is
     * "heard" when its value changes, not when a frame arrives. False for HID, and for an
     * acknowledged AA55 session whose frames stopped repeating (one frame = one transmission).
     */
    private fun streamingNow(session: DongleSession? = activeSession): Boolean {
        val protocol = session?.protocol ?: lastSessionProtocol
        if (protocol?.streamsContinuously != true) return false
        return !(session?.ackFrames == true && receptionStats.framesStoppedRepeating())
    }

    /** Once a minute on a streaming session: readings and value changes per wheel, for the experiment and diagnostics. */
    private fun logFrameStatsIfDue(session: DongleSession, now: Long) {
        if (!session.protocol.streamsContinuously) return
        val line = synchronized(wheelsLock) { receptionStats.takeStatsIfDue(now) } ?: return
        val mode = if (session.ackFrames) " (acknowledged, ${if (synchronized(wheelsLock) { receptionStats.framesStoppedRepeating() }) "not repeating" else "repeating"})" else ""
        debugLog.info("Frames", "Per minute, readings/changes$mode: ${line.ifEmpty { "none" }}")
    }

    /** Alerts kept for the session: a sensor that sent spikes, a slow leak (until inflated). */
    private fun sessionAlertsLocked(sensor: TireSensor): TireSensor {
        var checked = sensor
        if (spikeGuard.isFaulty(checked.id)) checked = checked.raise(AlertType.SENSOR_FAULTY, AlertLevel.ATTENTION)
        slowLeaks[checked.id]?.let { foundKpa ->
            val nowKpa = PressureTemperature.atReference(checked.pressureKpa, checked.temperatureCelsius)
            if (SlowLeak.refilled(foundKpa, nowKpa)) {
                slowLeaks.remove(checked.id)
                debugLog.info("Repository", "Slow leak cleared (inflated): ${checked.id}")
            } else {
                checked = checked.raise(AlertType.SLOW_LEAK, AlertLevel.ATTENTION)
            }
        }
        return checked
    }

    /**
     * Once per session, when at least three road wheels have been read live: compares each wheel's
     * pressure with its readings of a few days ago ([SlowLeak]). Reads the database off the lock.
     */
    private fun checkSlowLeaksOnceLocked() {
        val session = activeSession ?: return
        if (slowLeakCheckedFor === session) return
        val road = _wheels.value.filterKeys { it != WheelLayout.SPARE_SLOT }.values
            .filter { it.timestamp >= session.openedAtMs && it.alertType != AlertType.SENSOR_LOST }
        if (road.size < 3) return
        slowLeakCheckedFor = session
        val now = System.currentTimeMillis()
        repoScope.launch {
            try {
                val spans = road.associate { wheel ->
                    val rows = sensorDao.readingsBetween(wheel.id, now - SlowLeak.LOOKBACK_MS, now - SlowLeak.MIN_AGE_MS, SlowLeak.REFERENCE_READINGS)
                    val then = SlowLeak.reference(rows.map { PressureTemperature.atReference(it.pressureKpa, it.temperatureCelsius) })
                    wheel.id to SlowLeak.Span(then, PressureTemperature.atReference(wheel.pressureKpa, wheel.temperatureCelsius))
                }
                val found = SlowLeak.find(spans)
                synchronized(wheelsLock) {
                    slowLeaks.keys.retainAll(found)
                    found.forEach { id -> slowLeaks.getOrPut(id) { spans.getValue(id).nowKpa } }
                }
                val known = spans.count { it.value.thenKpa.isFinite() }
                debugLog.info("Repository", "Slow-leak check: $known wheels with history, leaking: ${found.ifEmpty { setOf("none") }.joinToString()}")
            } catch (e: Exception) {
                debugLog.warn("Repository", "Slow-leak check failed: ${e.message}")
            }
        }
    }

    /** [sensor] with [WheelCrossCheck] applied against the current wheels. Caller holds [wheelsLock]. */
    private fun crossCheckLocked(sensor: TireSensor, previous: TireSensor?, streaming: Boolean, now: Long): TireSensor {
        val wheels = _wheels.value
        val slot = wheels.entries.firstOrNull { it.value.id == sensor.id }?.key
        return WheelCrossCheck.apply(sensor, slot, wheels, previous, streaming, now)
    }

    /**
     * Periodic [WheelCrossCheck] of the wheels of a live [session]: a sensor that stops transmitting
     * (HID) produces no reading, so only this check can find it. Only raises alerts; a sensor's own
     * next reading clears them.
     */
    private fun crossCheckWheels(session: DongleSession, now: Long) {
        try {
            synchronized(wheelsLock) {
                if (activeSession !== session || !hasLiveSession(session)) return
                val streaming = streamingNow(session)
                val before = _wheels.value.values.associateBy { it.id }
                // Also a changed "hot since" with no alert yet: it has to be remembered.
                val changed = before.values.mapNotNull { wheel ->
                    crossCheckLocked(wheel, wheel, streaming, now).takeIf { it != wheel }
                }
                if (changed.isEmpty()) return
                _seenSensors.update { seen -> seen + changed.associateBy { it.id } }
                recomputeWheelsLocked()
                refreshConnectionStateLocked(now)
                requestSnapshotWriteLocked()
                val raised = changed.filter { it.alertType != before[it.id]?.alertType || it.alertLevel != before[it.id]?.alertLevel }
                if (raised.isNotEmpty()) {
                    debugLog.warn("Repository", "Cross-check: ${raised.joinToString { "${it.id} ${it.alertType} ${it.alertLevel}" }}")
                }
            }
        } catch (e: Exception) {
            debugLog.warn("Repository", "crossCheckWheels failed: ${e.message}")
        }
    }

    /** Records which AA55 receiver slots are empty (`09` answers) of the active [session] and re-places the wheels if that changed. */
    private fun applyAa55SlotIds(session: DongleSession, frames: List<Aa55AuxFrame.SensorId>) {
        try {
            synchronized(wheelsLock) {
                if (activeSession !== session) return
                val before = _aa55EmptySlots.value
                _aa55EmptySlots.value = Aa55EmptySlots.apply(before, frames)
                if (before != _aa55EmptySlots.value) {
                    republishWheelsLocked(
                        "AA55 empty slots: ${_aa55EmptySlots.value.sorted().ifEmpty { listOf("none") }.joinToString()}"
                    )
                }
            }
        } catch (e: Exception) {
            debugLog.warn("Repository", "applyAa55SlotIds failed: ${e.message}")
        }
    }

    /**
     * Forgets the previous session's empty slots (the ID query is re-sent on open). Readings of those
     * slots were the receiver's placeholder values, not sensors: they go too, so they cannot reach a
     * wheel before this session's `09` answers arrive.
     */
    private fun resetAa55EmptySlots() {
        synchronized(wheelsLock) {
            val stale = _aa55EmptySlots.value
            if (stale.isEmpty()) return
            _aa55EmptySlots.value = emptySet()
            _seenSensors.update { seen -> seen.filterValues { it.label !in stale } }
            republishWheelsLocked("AA55 empty slots reset")
        }
    }

    /**
     * Re-derives [wheels] from [seenSensors] and the current inputs; returns the previous wheels.
     * With [pruneAt] (a live reading's time) also prunes the seen sensors (and their alert memory) with
     * [WheelAssignment.retainSeen]. Restore and settings changes pass none: restored sensors off the
     * wheels and a long-silent sensor just set back to "Авто" stay available for mapping.
     * Caller holds [wheelsLock].
     */
    private fun recomputeWheelsLocked(pruneAt: Long? = null): Map<String, TireSensor> {
        val before = _wheels.value
        val mapping = settingsStore.wheelMapping.value
        val wheels = WheelAssignment.assign(
            seen = _seenSensors.value,
            wheelMapping = mapping,
            showSpareWheel = settingsStore.showSpareWheel.value,
            emptySlots = _aa55EmptySlots.value
        )
        if (pruneAt != null) {
            val kept = WheelAssignment.retainSeen(_seenSensors.value, wheels, mapping, pruneAt)
            if (kept.size != _seenSensors.value.size) _seenSensors.value = kept
            alertTracker.retain(kept.keys)
            receptionStats.retainSensors(kept.keys)
            historyThrottle.retain(kept.keys)
            slowLeaks.keys.retainAll(kept.keys)
        }
        _wheels.value = wheels
        return before
    }

    /**
     * Re-places the wheels after a change of mapping or spare toggle, without waiting for a frame.
     */
    private fun republishWheels(reason: String) {
        try {
            synchronized(wheelsLock) { republishWheelsLocked(reason) }
        } catch (e: Exception) {
            debugLog.warn("Repository", "republishWheels failed: ${e.message}")
        }
    }

    /**
     * Re-places the wheels from the last readings: a live state is re-evaluated (also when sensors
     * only swapped slots) and the snapshot follows the wheels (cleared when none is left).
     * Caller holds [wheelsLock], so these effects are ordered with the reader's.
     */
    private fun republishWheelsLocked(reason: String) {
        val before = recomputeWheelsLocked()
        val after = _wheels.value
        if (before == after) return
        val state = _state.value
        if (state is TpmsState.Connected || state is TpmsState.Alert) {
            refreshConnectionStateLocked(System.currentTimeMillis())
        }
        requestSnapshotWriteLocked()
        debugLog.info(
            "Repository",
            "Wheels re-placed ($reason): ${after.map { (slot, sensor) -> "$slot=${sensor.id}" }.joinToString().ifEmpty { "none" }}"
        )
    }

    /** Publishes Connected / Alert from [wheels] (slot order). Caller holds [wheelsLock]. */
    private fun refreshConnectionStateLocked(timestamp: Long) {
        try {
            val sensorList = _wheels.value.values.toList()
            if (sensorList.isEmpty()) {
                // No wheel left (settings change): an alert must not outlive its sensor's wheel.
                if (_state.value is TpmsState.Alert) updateState(TpmsState.Connected(emptyList(), timestamp))
                return
            }

            // The worst alert by level, then type (AlertRank); ties keep slot order.
            val alerting = sensorList.filter { it.isAlert }.maxWithOrNull { a, b ->
                AlertRank.compare(
                    a.alertType!! to (a.alertLevel ?: AlertLevel.ATTENTION),
                    b.alertType!! to (b.alertLevel ?: AlertLevel.ATTENTION)
                )
            }
            val newState = if (alerting != null && alerting.alertType != null) {
                TpmsState.Alert(
                    sensor = alerting,
                    type = alerting.alertType,
                    previousState = TpmsState.Connected(sensorList, timestamp)
                )
            } else {
                TpmsState.Connected(sensorList, timestamp)
            }
            updateState(newState)
        } catch (e: Exception) {
            debugLog.warn("Repository", "refreshConnectionState failed: ${e.message}")
        }
    }

    /**
     * Queues a snapshot of the current wheels (sensors off the wheels never reach it); no wheel left
     * clears the stored snapshot. Saved with the time the data was last confirmed live, so a re-save
     * after a settings change does not make old data look fresh. Caller holds [wheelsLock], so the
     * latest request always reflects the latest wheels.
     */
    private fun requestSnapshotWriteLocked() {
        snapshotWrites.value = SnapshotWrite(
            wheels = _wheels.value.values.associateBy { it.id },
            protocol = lastSessionProtocol,
            savedAtMs = lastLiveDataAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        )
    }


    private fun sensorSummary(sensor: TireSensor): String = runCatching {
        val pressure = if (sensor.pressureKpa.isFinite()) "%.0f".format(sensor.pressureKpa) else "?"
        val temp = if (sensor.temperatureCelsius.isFinite()) "%.0f".format(sensor.temperatureCelsius) else "?"
        "${sensor.label} $pressure kPa ${temp}°C"
    }.getOrElse {
        debugLog.warn("Repository", "sensorSummary failed for ${sensor.id}: ${it.message}")
        "${sensor.label} (unreadable)"
    }

    private fun TireSensor.toReading() = SensorReading(
        sensorId = id,
        pressureKpa = pressureKpa,
        temperatureCelsius = temperatureCelsius,
        batteryPercent = batteryPercent,
        alertType = alertType?.name,
        timestamp = timestamp
    )

    /** One pending write of the last-known snapshot; empty [wheels] clears it. */
    private data class SnapshotWrite(
        val wheels: Map<String, TireSensor>,
        val protocol: DongleProtocol?,
        val savedAtMs: Long
    ) {
        /**
         * Which sensors are on the wheels and what alert each has: a change is written without delay.
         * Computed by the snapshot writer, not under [wheelsLock] where the request is made.
         */
        fun alertKey(): Set<Triple<String, AlertType?, AlertLevel?>> =
            wheels.values.mapTo(HashSet()) { Triple(it.id, it.alertType, it.alertLevel) }
    }

    companion object {
        private const val RAW_TAG = "TPMS_RAW"
        /** Upper bound on how long one consumer iteration waits for data. */
        private const val RECEIVE_TICK_MS = 1_000L
        /** How often the wheels are cross-checked for silent / frozen sensors. */
        private const val CROSS_CHECK_INTERVAL_MS = 5_000L
        /** Sensor history kept in the database; older readings are deleted. */
        private const val HISTORY_RETENTION_MS = 30L * 24 * 60 * 60 * 1000
        private const val HISTORY_PRUNE_INTERVAL_MS = 60L * 60 * 1000
        /** Least gap between two last-known snapshot writes of unchanged wheels and alerts (changes and clears are written at once). */
        private const val SNAPSHOT_MIN_INTERVAL_MS = 15_000L
    }
}
