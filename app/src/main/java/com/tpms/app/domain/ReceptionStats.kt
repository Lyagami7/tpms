package com.tpms.app.domain

import com.tpms.app.domain.model.TireSensor

/**
 * Reception bookkeeping of the readings that reach the repository:
 * - per sensor, the last times it was heard → [heardInterval] (`TireSensor.intervalMs`);
 * - per session, the arrival gaps of readings → [framesStoppedRepeating] (an acknowledged AA55
 *   receiver whose frames no longer repeat);
 * - per session, readings and value changes per wheel label → [takeStatsIfDue], the once-a-minute
 *   log line.
 *
 * Pure and not thread-safe: the owner serialises every call.
 */
class ReceptionStats {

    /** When each sensor was last heard (a transmission, or a value change on AA55), newest last. */
    private val heardAt = HashMap<String, ArrayDeque<Long>>()

    /** Arrival gaps of readings in this session, newest last. */
    private val arrivalGaps = ArrayDeque<Long>()
    private val lastArrivalAt = HashMap<String, Long>()

    /** Readings and value changes per wheel label since [frameStatsSinceMs]. */
    private val frameStats = HashMap<String, IntArray>()
    private var frameStatsSinceMs = 0L

    /** A session opened at [openedAtMs]: arrival gaps and frame counts start over; heard times are kept. */
    fun startSession(openedAtMs: Long) {
        arrivalGaps.clear()
        lastArrivalAt.clear()
        frameStats.clear()
        frameStatsSinceMs = openedAtMs
    }

    /** Keeps the heard times of the sensors in [ids] only. */
    fun retainSensors(ids: Set<String>) {
        heardAt.keys.retainAll(ids)
    }

    /** Forgets the heard times of every sensor. */
    fun forgetSensors() {
        heardAt.clear()
    }

    /** A reading of sensor [id] arrived at [at]. */
    fun recordArrival(id: String, at: Long) {
        lastArrivalAt[id]?.let { last ->
            val gap = at - last
            if (gap > 0L) {
                arrivalGaps.addLast(gap)
                while (arrivalGaps.size > ARRIVAL_GAPS_KEPT) arrivalGaps.removeFirst()
            }
        }
        lastArrivalAt[id] = at
    }

    /** Readings of this session arrive seconds apart, not every cycle: the receiver no longer repeats. */
    fun framesStoppedRepeating(): Boolean {
        if (arrivalGaps.size < MIN_ARRIVAL_GAPS) return false
        return WheelCrossCheck.median(arrivalGaps.sorted()) >= REPEATING_GAP_MS
    }

    /**
     * Records a reading of sensor [id] at [at] ([heard]: it counts as a transmission) and returns its
     * interval: the median gap between its last times heard; 0 until two gaps are known.
     */
    fun heardInterval(id: String, at: Long, heard: Boolean): Long {
        val times = heardAt.getOrPut(id) { ArrayDeque() }
        if (heard && times.lastOrNull() != at) {
            times.addLast(at)
            while (times.size > HEARD_TIMES_KEPT) times.removeFirst()
        }
        if (times.size < 3) return 0L
        val gaps = times.zipWithNext { a, b -> b - a }.filter { it > 0L }.sorted()
        return if (gaps.isEmpty()) 0L else WheelCrossCheck.median(gaps)
    }

    /** Counts a reading of wheel [label]; [changed]: its value changed. */
    fun countFrame(label: String, changed: Boolean) {
        val counts = frameStats.getOrPut(label) { IntArray(2) }
        counts[0]++
        if (changed) counts[1]++
    }

    /**
     * Once per [FRAME_STATS_INTERVAL_MS]: the counts since the last call as "label readings/changes"
     * (labels sorted; empty when nothing was counted) and starts counting over. Null while not due.
     */
    fun takeStatsIfDue(now: Long): String? {
        if (now - frameStatsSinceMs < FRAME_STATS_INTERVAL_MS) return null
        frameStatsSinceMs = now
        val text = frameStats.toSortedMap().entries.joinToString { (label, c) -> "$label ${c[0]}/${c[1]}" }
        frameStats.clear()
        return text
    }

    companion object {
        /**
         * Since when [reading]'s value (pressure as reported, temperature, flags) is unchanged: carried
         * over from [previous] while it stays the same (its [TireSensor.timestamp] when it has no
         * [TireSensor.valueSinceMs] yet), else [reading]'s own time.
         */
        fun valueSince(reading: TireSensor, previous: TireSensor?): Long {
            if (previous == null) return reading.timestamp
            val same = previous.rawPressureKpa == reading.rawPressureKpa &&
                previous.temperatureCelsius == reading.temperatureCelsius &&
                previous.flags == reading.flags
            return if (same) previous.valueSinceMs.takeIf { it > 0L } ?: previous.timestamp else reading.timestamp
        }

        private const val HEARD_TIMES_KEPT = 9
        private const val ARRIVAL_GAPS_KEPT = 40
        private const val MIN_ARRIVAL_GAPS = 8
        /** A repeating AA55 receiver sends each slot every ~2 s; longer median gaps mean it stopped repeating. */
        private const val REPEATING_GAP_MS = 5_000L
        private const val FRAME_STATS_INTERVAL_MS = 60_000L
    }
}
