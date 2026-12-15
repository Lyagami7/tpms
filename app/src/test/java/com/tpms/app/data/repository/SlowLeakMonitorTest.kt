package com.tpms.app.data.repository

import com.tpms.app.data.usb.DongleSession
import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.TireSensor
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SlowLeakMonitorTest {

    private val dao = FakeSensorDao().apply {
        // A was at 250 kPa a few days ago, the others at 230: A lost 25 kPa, they lost none.
        history = mapOf(
            "A" to List(5) { historyRow("A", 250f) },
            "B" to List(5) { historyRow("B", 230f) },
            "C" to List(5) { historyRow("C", 230f) },
            "D" to List(5) { historyRow("D", 230f) }
        )
    }
    private val log = recordingLog()
    private val lock = Any()
    private val now = System.currentTimeMillis()

    private fun session(openedAtMs: Long = now - 1_000L) = mockk<DongleSession>().also {
        every { it.openedAtMs } returns openedAtMs
    }

    private fun road(vararg wheels: Pair<String, TireSensor>) = linkedMapOf(*wheels)

    private val leaking = road("FL" to sensor("A", 225f, now), "FR" to sensor("B", 230f, now), "RL" to sensor("C", 230f, now))

    private fun TestScope.monitor() = SlowLeakMonitor(dao, log, this, lock)

    private fun SlowLeakMonitor.check(session: DongleSession, wheels: Map<String, TireSensor>) =
        synchronized(lock) { checkOnceLocked(session, wheels) }

    private fun SlowLeakMonitor.apply(sensor: TireSensor) = synchronized(lock) { applyLocked(sensor) }

    @Test
    fun aLeakRaisesSlowLeakUntilInflated() = runTest(UnconfinedTestDispatcher()) {
        val monitor = monitor()
        monitor.check(session(), leaking)
        runCurrent()
        assertEquals(AlertType.SLOW_LEAK, monitor.apply(sensor("A", 225f, now)).alertType)
        assertNull(monitor.apply(sensor("B", 230f, now)).alertType)
        // +5 kPa is no refill.
        assertEquals(AlertType.SLOW_LEAK, monitor.apply(sensor("A", 230f, now)).alertType)
        // +20 kPa is: the leak is forgotten, also when the pressure falls again.
        assertNull(monitor.apply(sensor("A", 245f, now)).alertType)
        assertNull(monitor.apply(sensor("A", 225f, now)).alertType)
        assertTrue(log.hasMessage("Slow leak cleared (inflated): A"))
    }

    @Test
    fun theCheckRunsOncePerSession() = runTest(UnconfinedTestDispatcher()) {
        val monitor = monitor()
        val first = session()
        monitor.check(first, leaking)
        runCurrent()
        monitor.check(first, leaking)
        runCurrent()
        assertEquals(3, dao.historyReads.size)
        assertEquals(1, log.entries.value.count { it.message.startsWith("Slow-leak check:") })
        monitor.check(session(), leaking)
        runCurrent()
        assertEquals(6, dao.historyReads.size)
    }

    @Test
    fun fewerThanThreeLiveRoadWheelsAreNotChecked() = runTest(UnconfinedTestDispatcher()) {
        val monitor = monitor()
        val s = session()
        // The spare does not count.
        monitor.check(s, road("FL" to sensor("A", 225f, now), "FR" to sensor("B", 230f, now), "SP" to sensor("D", 230f, now)))
        // A lost sensor does not count.
        monitor.check(s, road("FL" to sensor("A", 225f, now), "FR" to sensor("B", 230f, now), "RL" to sensor("C", 230f, now, AlertType.SENSOR_LOST)))
        // A reading from before this session (restored) does not count.
        monitor.check(s, road("FL" to sensor("A", 225f, now), "FR" to sensor("B", 230f, now), "RL" to sensor("C", 230f, now - 60_000L)))
        runCurrent()
        assertTrue(dao.historyReads.isEmpty())
        // Skipped checks do not use up the session's one check.
        monitor.check(s, leaking)
        runCurrent()
        assertEquals(AlertType.SLOW_LEAK, monitor.apply(sensor("A", 225f, now)).alertType)
    }

    @Test
    fun retainAndClearForgetLeaks() = runTest(UnconfinedTestDispatcher()) {
        val monitor = monitor()
        monitor.check(session(), leaking)
        runCurrent()
        synchronized(lock) { monitor.retainLocked(setOf("B")) }
        assertNull(monitor.apply(sensor("A", 225f, now)).alertType)

        val other = monitor()
        other.check(session(), leaking)
        runCurrent()
        synchronized(lock) { other.clearLocked() }
        assertNull(other.apply(sensor("A", 225f, now)).alertType)
    }
}
