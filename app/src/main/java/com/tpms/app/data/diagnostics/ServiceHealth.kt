package com.tpms.app.data.diagnostics

import com.tpms.app.domain.CoarseAge
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ServiceHealth @Inject constructor() {
    val serviceStartedAtMs: Long = System.currentTimeMillis()

    @Volatile var pollCount: Long = 0
        private set
    /** Counted by the session loop and by a session closed on another thread (service stop). */
    private val reconnects = AtomicLong()
    val reconnectCount: Long get() = reconnects.get()
    @Volatile var staleReconnectCount: Long = 0
        private set
    @Volatile var lastPollCompletedAtMs: Long = 0
        private set
    @Volatile var lastError: String? = null
        private set

    fun recordPollStart() {
        pollCount++
    }

    fun recordPollCompleted() {
        lastPollCompletedAtMs = System.currentTimeMillis()
    }

    fun recordReconnect() {
        reconnects.incrementAndGet()
    }

    fun recordStaleReconnect() {
        staleReconnectCount++
        reconnects.incrementAndGet()
    }

    fun recordError(message: String) {
        lastError = message
    }

    fun uptimeSeconds(now: Long = System.currentTimeMillis()): Long =
        (now - serviceStartedAtMs).coerceAtLeast(0) / 1000

    /**
     * One-line health summary. [coarse] (the persistent notification): uptime as [CoarseAge] and no
     * poll count, so the line does not change every second; the diagnostic report keeps the exact form.
     */
    fun healthLine(
        frameAgeSec: Long?,
        isReconnecting: Boolean,
        protocolUnhealthy: Boolean,
        coarse: Boolean = false
    ): String {
        val health = when {
            isReconnecting -> "reconnecting"
            protocolUnhealthy -> "protocol_warn"
            frameAgeSec == null -> "no_data"
            frameAgeSec <= 30 -> "ok"
            frameAgeSec <= 90 -> "stale"
            else -> "critical"
        }
        val err = lastError?.let { " err=$it" }.orEmpty()
        if (coarse) {
            return "health=$health uptime=${CoarseAge.format(uptimeSeconds())} reconn=$reconnectCount stale=$staleReconnectCount$err"
        }
        return "health=$health uptime=${uptimeSeconds()}s polls=$pollCount reconn=$reconnectCount stale=$staleReconnectCount$err"
    }

    fun reportBlock(): String = buildString {
        appendLine("--- Service health ---")
        appendLine("uptime_sec: ${uptimeSeconds()}")
        appendLine("poll_count: $pollCount")
        appendLine("reconnect_count: $reconnectCount")
        appendLine("stale_reconnect_count: $staleReconnectCount")
        appendLine("last_poll_completed_ms: $lastPollCompletedAtMs")
        lastError?.let { appendLine("last_error: $it") }
    }
}
