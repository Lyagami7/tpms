package com.tpms.app.service

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Wakes of the session loop's waits. Any thread calls [wake]; the loop alone calls [mark],
 * [await] and [consumeSearchReset].
 *
 * Wake counters are bumped before the bell rings. A wait honours only bumps newer than a [Mark]
 * the loop takes before the work the wait follows: the search wait from the top of the no-dongle
 * iteration (before findDongle), the post-session wait from the moment the session ended. So a
 * wake sent while a session was live does not cut the next wait short, but one sent during the
 * search, the open or the session cleanup is not lost.
 * - [Kind.SEARCH]: every wake (user start, CHECK_NOW, SCREEN_ON, attach, permission) — cuts the
 *   no-dongle search wait.
 * - [Kind.PAUSE]: only wakes that reset recovery (SCREEN_ON, attach, permission) — may also cut a
 *   recovery pause (the reopen delay, incl. the 30 s silent-dongle pause).
 */
class WakeSignals {

    enum class Kind { SEARCH, PAUSE }

    /** A snapshot of the [kind] counter; [await] ends only on wakes after it. */
    data class Mark(val kind: Kind, val generation: Long)

    private val searchWakes = AtomicLong()
    private val pauseBreaks = AtomicLong()
    private val bell = Channel<Unit>(Channel.CONFLATED)

    /** Set by a wake; the session loop drops its search backoff back to the minimum. */
    private val searchReset = AtomicBoolean(false)

    /**
     * Wakes the dongle search at minimum backoff. [breakPause] (only where recovery was reset:
     * SCREEN_ON, attach, permission granted) also ends a running recovery pause.
     */
    fun wake(breakPause: Boolean = false) {
        searchReset.set(true)
        searchWakes.incrementAndGet()
        if (breakPause) pauseBreaks.incrementAndGet()
        bell.trySend(Unit)
    }

    fun mark(kind: Kind): Mark = Mark(kind, counter(kind).get())

    /**
     * Waits [timeoutMs] or until the counter of [since] has moved past it; bumps up to [since] are
     * stale and ignored. Returns at once if a bump already landed, or if [timeoutMs] is not
     * positive. True when a wake ended the wait; false on timeout, including a non-positive
     * [timeoutMs] even if a bump already landed.
     */
    suspend fun await(timeoutMs: Long, since: Mark): Boolean {
        val wakes = counter(since.kind)
        bell.tryReceive() // a stale ring; a bump after `since` is still seen by the check below
        return withTimeoutOrNull(timeoutMs) {
            while (wakes.get() == since.generation) bell.receive()
            true
        } ?: false
    }

    /** Whether a wake asked for the minimal search backoff since the last call; clears the request. */
    fun consumeSearchReset(): Boolean = searchReset.getAndSet(false)

    private fun counter(kind: Kind): AtomicLong = when (kind) {
        Kind.SEARCH -> searchWakes
        Kind.PAUSE -> pauseBreaks
    }
}
