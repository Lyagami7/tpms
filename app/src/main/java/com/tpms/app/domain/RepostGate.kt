package com.tpms.app.domain

/**
 * Skips re-sending output that would look the same: [shouldPost] is true when nothing was posted
 * yet (or after [forget]), when the content [key] differs from the last one [posted], or when
 * [maxIntervalMs] has passed since that post (also if the clock went back). Not thread-safe: one
 * owner thread (or one coroutine) calls it.
 */
class RepostGate<K : Any>(private val maxIntervalMs: Long) {

    private var lastKey: K? = null
    private var lastPostedAtMs = 0L

    fun shouldPost(key: K, nowMs: Long): Boolean {
        val last = lastKey ?: return true
        return key != last || nowMs - lastPostedAtMs !in 0 until maxIntervalMs
    }

    /** [key] was posted successfully at [nowMs]. */
    fun posted(key: K, nowMs: Long) {
        lastKey = key
        lastPostedAtMs = nowMs
    }

    /** The posted output may no longer match its key (configuration change, another poster): post again. */
    fun forget() {
        lastKey = null
    }
}
