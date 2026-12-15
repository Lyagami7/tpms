package com.tpms.app.service

import com.tpms.app.service.WakeSignals.Kind
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeSignalsTest {

    private val signals = WakeSignals()

    /** Long enough never to elapse in a passing test; the guard fails a hang instead. */
    private val long = 60_000L
    private val short = 50L

    private fun <T> test(block: suspend kotlinx.coroutines.CoroutineScope.() -> T): T =
        runBlocking { withTimeout(10_000L) { block() } }

    @Test
    fun aWakeAfterTheMarkEndsTheWaitAtOnce() = test {
        val mark = signals.mark(Kind.SEARCH)
        signals.wake()
        assertTrue(signals.await(long, mark))
    }

    @Test
    fun aWakeBeforeTheMarkIsStale() = test {
        signals.wake(breakPause = true)
        val mark = signals.mark(Kind.SEARCH)
        assertFalse(signals.await(short, mark))
    }

    @Test
    fun aStaleRingDoesNotHideALaterWake() = test {
        signals.wake()
        val mark = signals.mark(Kind.SEARCH)
        launch(Dispatchers.Default) {
            delay(20)
            signals.wake()
        }
        assertTrue(signals.await(long, mark))
    }

    @Test
    fun aWakeDuringTheWaitEndsIt() = test {
        val mark = signals.mark(Kind.PAUSE)
        var woke = false
        // Undispatched: the waiter runs until it is suspended in the bell's receive().
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { woke = signals.await(long, mark) }
        signals.wake(breakPause = true)
        waiter.join()
        assertTrue(woke)
    }

    @Test
    fun aSearchWakeDoesNotCutAPause() = test {
        val mark = signals.mark(Kind.PAUSE)
        signals.wake(breakPause = false)
        assertFalse(signals.await(short, mark))
    }

    @Test
    fun aPauseBreakAlsoCutsTheSearchWait() = test {
        val mark = signals.mark(Kind.SEARCH)
        signals.wake(breakPause = true)
        assertTrue(signals.await(long, mark))
    }

    @Test
    fun aWakeDuringTheWorkBeforeTheWaitIsNotLost() = test {
        // Mark, then work (search / open / cleanup) during which another thread wakes, then wait.
        val mark = signals.mark(Kind.PAUSE)
        Thread { signals.wake(breakPause = true) }.apply { start() }.join()
        assertTrue(signals.await(long, mark))
    }

    @Test
    fun aNonPositiveTimeoutReturnsAtOnce() = test {
        val mark = signals.mark(Kind.PAUSE)
        assertFalse(signals.await(0L, mark))
        signals.wake(breakPause = true)
        assertFalse(signals.await(0L, mark))
    }

    @Test
    fun manyConcurrentWakesAreNeverLost() = test {
        repeat(500) {
            val mark = signals.mark(Kind.SEARCH)
            val waker = Thread { signals.wake() }.apply { start() }
            assertTrue(signals.await(long, mark))
            waker.join()
        }
    }

    @Test
    fun searchResetIsSetByAnyWakeAndConsumedOnce() {
        assertFalse(signals.consumeSearchReset())
        signals.wake()
        assertTrue(signals.consumeSearchReset())
        assertFalse(signals.consumeSearchReset())
        signals.wake(breakPause = true)
        assertTrue(signals.consumeSearchReset())
    }
}
