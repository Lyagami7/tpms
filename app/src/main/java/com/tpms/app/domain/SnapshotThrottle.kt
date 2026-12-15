package com.tpms.app.domain

/**
 * How often the last-known snapshot file is rewritten. Each write rewrites a file: a streaming
 * receiver would otherwise write every few seconds. After a successful write of wheels, steady
 * repeats (same [K], i.e. same wheels with the same alerts) wait up to [minIntervalMs] and only the
 * newest of them is written. A clear (no wheel left, key null) or a changed key is written at once:
 * FYT may kill the process right after ACC off. After a failed write or a clear nothing waits.
 * Pure and not thread-safe: one writer coroutine calls it.
 */
class SnapshotThrottle<K : Any>(private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS) {

    /** Key of the last successful write of wheels, while its repeats are held; null = nothing held. */
    private var heldKey: K? = null
    private var heldUntilMs = 0L

    /** A write of [key] (null = clear) ended at [nowMs], [success] or not. */
    fun written(key: K?, success: Boolean, nowMs: Long) {
        if (success && key != null) {
            heldKey = key
            heldUntilMs = nowMs + minIntervalMs
        } else {
            heldKey = null
        }
    }

    /** How long, from [nowMs], a steady repeat of the last write still waits; 0 = not at all. */
    fun holdMs(nowMs: Long): Long =
        if (heldKey == null) 0L else (heldUntilMs - nowMs).coerceIn(0L, minIntervalMs)

    /** A request of [key] (null = clear) is written without waiting for the hold to end. */
    fun breaksHold(key: K?): Boolean = key == null || key != heldKey

    companion object {
        /** Least gap between two writes of unchanged wheels and alerts (changes and clears are written at once). */
        const val DEFAULT_MIN_INTERVAL_MS = 15_000L
    }
}
