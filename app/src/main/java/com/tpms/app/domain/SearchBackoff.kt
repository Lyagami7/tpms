package com.tpms.app.domain

/**
 * The wait between dongle searches that found nothing: starts at [minMs], doubles after every
 * miss up to [maxMs], and drops back to [minMs] once a dongle opens ([reset]) or when a wake asked
 * for it ([afterMiss] with `resetRequested`). Not thread-safe: owned by the session loop.
 */
class SearchBackoff(
    private val minMs: Long = MIN_INTERVAL_MS,
    private val maxMs: Long = MAX_INTERVAL_MS
) {
    /** How long the next no-dongle wait lasts. */
    var currentMs: Long = minMs
        private set

    /** A search found nothing and its wait is over: the next wait is longer, or minimal after a wake. */
    fun afterMiss(resetRequested: Boolean) {
        currentMs = if (resetRequested) minMs else (currentMs * 2).coerceAtMost(maxMs)
    }

    /** A dongle opened: the next search (after this session) starts fast again. */
    fun reset() {
        currentMs = minMs
    }

    companion object {
        const val MIN_INTERVAL_MS = 1_000L
        const val MAX_INTERVAL_MS = 5_000L
    }
}
