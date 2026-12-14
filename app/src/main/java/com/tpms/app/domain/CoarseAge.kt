package com.tpms.app.domain

/**
 * An age in seconds rounded down to a step that grows with it, for text that should not change
 * every second (the persistent notification): "<10s", then 10 s steps ("10s" … "50s"), then
 * whole minutes ("1m" … "59m"), then hours and minutes ("1h05m"). Never claims an age younger
 * than the real one, except "<10s".
 */
object CoarseAge {

    fun format(seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        return when {
            s < 10L -> "<10s"
            s < 60L -> "${s / 10 * 10}s"
            s < 3_600L -> "${s / 60}m"
            // Templates, not String.format: the default locale may use other digits.
            else -> "${s / 3_600}h${(s % 3_600 / 60).toString().padStart(2, '0')}m"
        }
    }
}
