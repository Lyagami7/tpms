package com.tpms.app.domain

import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.TireSensor

/**
 * Alerts a single sensor cannot raise on its own, found by comparing it with the other wheels.
 * Pure; applied by the repository after [AlertEvaluator]. A cross-wheel alert replaces the wheel's
 * own one only when it ranks higher ([AlertRank]).
 *
 * - **Not responding** (SENSOR_LOST): the sensor has been quiet for [INTERVALS_TO_LOST] times the
 *   other wheels' typical gap ([TireSensor.intervalMs], median over the peers), kept within bounds,
 *   while at least [MIN_ACTIVE_PEERS] others were heard much more recently (the car is moving, the
 *   receiver works). Usually a dead battery, so ATTENTION; FAULT when the pressure was low or falling
 *   before ([AlertEvaluator.LOST_FALL_KPA]): a burst tyre can destroy its sensor.
 *   - HID: "heard" = a transmission (honest timestamp); bounds [HID_LOST_MIN_MS]..[HID_LOST_MAX_MS].
 *   - AA55/Deelife: the receiver repeats its slot cache forever, so a dead sensor freezes on its
 *     last reading; "heard" = the value changed ([TireSensor.valueSinceMs]), gaps are gaps between
 *     changes; bounds [FROZEN_LOST_MIN_MS]..[FROZEN_LOST_MAX_MS] (a healthy wheel can hold one value
 *     for minutes on a steady road).
 *   - Sticky: once lost, it stays lost until the sensor itself changes.
 * - **Lower than its axle mate** (AXLE_GAP, ATTENTION): [AXLE_GAP_RAISE_KPA] below the other wheel of
 *   its axle (cleared below [AXLE_GAP_CLEAR_KPA]); the mate's pressure is brought to this wheel's
 *   temperature first, and a mate not heard for the lost limit longer than this wheel is not
 *   compared (a dead-battery sensor frozen on an old, warm reading would make its mate look low).
 * - **Hot wheel** (HOT_WHEEL, ATTENTION): [HOT_RAISE_C] hotter than the mean of the other road wheels
 *   heard within [HOT_PEER_WINDOW_MS] (at least [MIN_ACTIVE_PEERS]) for [HOT_HOLD_MS] (cleared below
 *   [HOT_CLEAR_C]): a dragging brake or a failing bearing. [TireSensor.hotSinceMs] carries the start.
 *
 * The spare is never checked nor used as a peer. Thresholds to be tuned on hardware.
 */
object WheelCrossCheck {

    const val INTERVALS_TO_LOST = 10
    const val HID_LOST_MIN_MS = 2 * 60_000L
    const val HID_LOST_MAX_MS = 30 * 60_000L
    const val FROZEN_LOST_MIN_MS = 10 * 60_000L
    const val FROZEN_LOST_MAX_MS = 45 * 60_000L
    const val MIN_ACTIVE_PEERS = 2

    /** A peer counts as heard when its last change is at most this share of this sensor's silence old. */
    private const val ACTIVE_PEER_SHARE = 3

    const val AXLE_GAP_RAISE_KPA = 40f
    const val AXLE_GAP_CLEAR_KPA = 30f

    const val HOT_RAISE_C = 20f
    const val HOT_CLEAR_C = 15f
    const val HOT_HOLD_MS = 5 * 60_000L
    const val HOT_PEER_WINDOW_MS = 10 * 60_000L

    private val AXLE_MATES = mapOf("FL" to "FR", "FR" to "FL", "RL" to "RR", "RR" to "RL")

    /**
     * [sensor] (own alert already applied) with the cross-wheel alerts added.
     *
     * @param slot the wheel slot [sensor] sits on, null if not placed.
     * @param wheels the current wheels (slot → sensor); [sensor]'s own entry is ignored.
     * @param previous the sensor's previous reading (its alert from the last check), null if none.
     * @param streaming the session's receiver repeats frames continuously (AA55/Deelife).
     */
    fun apply(
        sensor: TireSensor,
        slot: String?,
        wheels: Map<String, TireSensor>,
        previous: TireSensor?,
        streaming: Boolean,
        now: Long
    ): TireSensor {
        if (WheelLayout.isSpare(sensor)) return sensor
        val peers = wheels.values.filter { it.id != sensor.id && !WheelLayout.isSpare(it) }
        val lostAfter = lostAfterMs(peers, streaming)
        val wasLost = previous?.alertType == AlertType.SENSOR_LOST && !previous.flags.noSignal
        if (isLost(sensor, peers, lostAfter, wasLost, streaming, now)) {
            return sensor.raise(AlertType.SENSOR_LOST, lostLevel(sensor, previous))
        }

        val hotSince = hotSince(sensor, peers, previous, streaming, now)
        var checked = if (hotSince != sensor.hotSinceMs) sensor.copy(hotSinceMs = hotSince) else sensor
        if (hotSince != null && now - hotSince >= HOT_HOLD_MS) checked = checked.raise(AlertType.HOT_WHEEL, AlertLevel.ATTENTION)

        val mate = slot?.let { AXLE_MATES[it] }?.let { wheels[it] }?.takeIf { it.id != sensor.id }
        val wasLow = previous?.alertType == AlertType.AXLE_GAP
        if (isLowAgainstAxle(sensor, mate, wasLow, lostAfter, streaming)) checked = checked.raise(AlertType.AXLE_GAP, AlertLevel.ATTENTION)
        return checked
    }

    /** [this] with [type] at [level], unless its current alert ranks at least as high. */
    fun TireSensor.raise(type: AlertType, level: AlertLevel): TireSensor {
        val current = alertType?.let { it to (alertLevel ?: AlertLevel.ATTENTION) }
        if (current != null && AlertRank.compare(current, type to level) >= 0) return this
        return copy(alertType = type, alertLevel = level)
    }

    /** When [sensor] was last heard: HID its last transmission, streaming its value start. */
    fun lastChangeAtMs(sensor: TireSensor, streaming: Boolean): Long =
        if (streaming) sensor.valueSinceMs.takeIf { it > 0L } ?: sensor.timestamp else sensor.timestamp

    /**
     * How long a sensor may stay quiet: [INTERVALS_TO_LOST] × the median of the peers' typical gaps,
     * within the protocol's bounds; the upper bound while no gap is known.
     */
    fun lostAfterMs(peers: List<TireSensor>, streaming: Boolean): Long {
        val min = if (streaming) FROZEN_LOST_MIN_MS else HID_LOST_MIN_MS
        val max = if (streaming) FROZEN_LOST_MAX_MS else HID_LOST_MAX_MS
        val gaps = peers.map { it.intervalMs }.filter { it > 0L }.sorted()
        if (gaps.isEmpty()) return max
        return (median(gaps) * INTERVALS_TO_LOST).coerceIn(min, max)
    }

    /** Median of a sorted non-empty list (the lower middle for an even size). */
    fun median(sorted: List<Long>): Long = sorted[(sorted.size - 1) / 2]

    private fun isLost(
        sensor: TireSensor,
        peers: List<TireSensor>,
        lostAfter: Long,
        wasLost: Boolean,
        streaming: Boolean,
        now: Long
    ): Boolean {
        val quietFor = now - lastChangeAtMs(sensor, streaming)
        if (quietFor < lostAfter) return false
        if (wasLost) return true
        val active = peers.count { now - lastChangeAtMs(it, streaming) <= quietFor / ACTIVE_PEER_SHARE }
        return active >= MIN_ACTIVE_PEERS
    }

    /** FAULT when the pressure was low or falling before the sensor went quiet, else ATTENTION. */
    private fun lostLevel(sensor: TireSensor, previous: TireSensor?): AlertLevel {
        val before = previous ?: sensor
        val wasLow = before.alertType == AlertType.LOW_PRESSURE || before.alertType == AlertType.PRESSURE_DROP
        val fall = maxOf(before.recentDropKpa ?: 0f, sensor.recentDropKpa ?: 0f)
        val wasFault = before.alertType == AlertType.SENSOR_LOST && before.alertLevel == AlertLevel.FAULT
        return if (wasLow || wasFault || fall >= AlertEvaluator.LOST_FALL_KPA) AlertLevel.FAULT else AlertLevel.ATTENTION
    }

    private fun hotSince(
        sensor: TireSensor,
        peers: List<TireSensor>,
        previous: TireSensor?,
        streaming: Boolean,
        now: Long
    ): Long? {
        if (!sensor.temperatureCelsius.isFinite()) return null
        val heard = peers.filter {
            it.alertType != AlertType.SENSOR_LOST && it.temperatureCelsius.isFinite() &&
                now - lastChangeAtMs(it, streaming) <= HOT_PEER_WINDOW_MS
        }
        if (heard.size < MIN_ACTIVE_PEERS) return null
        val excess = sensor.temperatureCelsius - heard.map { it.temperatureCelsius }.average().toFloat()
        val held = previous?.hotSinceMs
        val hot = excess >= HOT_RAISE_C || (held != null && excess >= HOT_CLEAR_C)
        return if (hot) held ?: now else null
    }

    private fun isLowAgainstAxle(
        sensor: TireSensor,
        mate: TireSensor?,
        wasLow: Boolean,
        lostAfter: Long,
        streaming: Boolean
    ): Boolean {
        if (mate == null || mate.alertType == AlertType.SENSOR_LOST) return false
        if (lastChangeAtMs(sensor, streaming) - lastChangeAtMs(mate, streaming) >= lostAfter) return false
        val matePressure = PressureTemperature.atTemperature(mate.pressureKpa, mate.temperatureCelsius, sensor.temperatureCelsius)
        if (!sensor.pressureKpa.isFinite() || !matePressure.isFinite()) return false
        val gap = matePressure - sensor.pressureKpa
        return gap >= if (wasLow) AXLE_GAP_CLEAR_KPA else AXLE_GAP_RAISE_KPA
    }
}
