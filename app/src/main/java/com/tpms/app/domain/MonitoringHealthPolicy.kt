package com.tpms.app.domain

object MonitoringHealthPolicy {

    const val DISCONNECT_ALERT_MS = 120_000L
    const val SERVICE_HEARTBEAT_STALE_MS = 90_000L
    const val SERVICE_LIVENESS_INTERVAL_MS = 5 * 60 * 1000L

    fun shouldAlertMonitoringOffline(disconnectedSinceMs: Long?, now: Long = System.currentTimeMillis()): Boolean {
        val since = disconnectedSinceMs ?: return false
        return now - since >= DISCONNECT_ALERT_MS
    }

    /**
     * Monitoring is blind: wheels are known (live or restored) but no live data reaches them — no
     * open session (dongle gone, reconnecting, no permission, stuck), or a streaming session without
     * valid frames for [DISCONNECT_ALERT_MS]. HID may legitimately be quiet, so only a missing
     * session counts there.
     */
    fun isBlind(hasWheels: Boolean, hasLiveSession: Boolean, streamingWithoutFrames: Boolean): Boolean =
        hasWheels && (!hasLiveSession || streamingWithoutFrames)

    /** [blindSinceMs]: start of the current blind spell; [due]: "monitoring not working" fell due in it. */
    data class BlindState(val blindSinceMs: Long? = null, val due: Boolean = false)

    /**
     * "Monitoring not working" falls due once per blind spell, when the spell lasted
     * [DISCONNECT_ALERT_MS] with the screen on, counted from the later of the spell's start and the
     * last SCREEN_ON ([screenOnAtMs]; reconnecting after a wake is not a fault); it ends when live
     * data is back. With the screen off it does not fall due (the car is parked).
     */
    fun nextBlind(
        state: BlindState,
        blind: Boolean,
        screenOn: Boolean,
        screenOnAtMs: Long,
        now: Long
    ): BlindState {
        if (!blind) return BlindState()
        val next = state.copy(blindSinceMs = state.blindSinceMs ?: now)
        if (state.due || !screenOn) return next
        val from = maxOf(next.blindSinceMs ?: now, screenOnAtMs)
        return if (now - from >= DISCONNECT_ALERT_MS) next.copy(due = true) else next
    }
}
