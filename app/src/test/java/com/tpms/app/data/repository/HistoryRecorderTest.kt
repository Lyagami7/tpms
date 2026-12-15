package com.tpms.app.data.repository

import com.tpms.app.domain.model.AlertType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HistoryRecorderTest {

    private val dao = FakeSensorDao()
    private val log = recordingLog()
    private val history = HistoryRecorder(dao, log)

    @Test
    fun repeatsAreThrottledChangesAreNot() {
        assertTrue(history.shouldRecord(sensor("A", 230f, 1_000L)))
        assertFalse(history.shouldRecord(sensor("A", 230f, 3_000L)))
        assertTrue(history.shouldRecord(sensor("A", 229f, 5_000L)))
        assertTrue(history.shouldRecord(sensor("A", 229f, 7_000L, AlertType.LOW_PRESSURE)))
        assertTrue(history.shouldRecord(sensor("A", 229f, 67_000L, AlertType.LOW_PRESSURE)))
    }

    @Test
    fun retainEmptyForgetsEverySensor() {
        assertTrue(history.shouldRecord(sensor("A", 230f, 1_000L)))
        history.retain(emptySet())
        assertTrue(history.shouldRecord(sensor("A", 230f, 2_000L)))
    }

    @Test
    fun recordInsertsAndPrunesOncePerHour() = runTest {
        history.record(sensor("A", 230f, 1_000L, AlertType.LOW_PRESSURE))
        history.record(sensor("A", 229f, 2_000L))
        assertEquals(listOf("LOW_PRESSURE", null), dao.inserted.map { it.alertType })
        // The first insert of the process prunes; the next one is within the hour.
        assertEquals(1, dao.prunedBefore.size)
        val cutoff = System.currentTimeMillis() - HistoryRecorder.RETENTION_MS
        assertTrue(dao.prunedBefore.single() in cutoff - 60_000L..cutoff)
    }

    @Test
    fun aFailedInsertIsLoggedNotThrown() = runTest {
        dao.failInsert = IllegalStateException("disk full")
        history.record(sensor("A", 230f, 1_000L))
        assertTrue(log.hasMessage("DB insert failed: disk full"))
        // The prune still runs.
        assertEquals(1, dao.prunedBefore.size)
    }

    @Test
    fun aCancellationIsRethrown() = runTest {
        dao.failInsert = CancellationException("cancelled")
        try {
            history.record(sensor("A", 230f, 1_000L))
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
        assertFalse(log.hasMessage("DB insert failed"))
    }
}
