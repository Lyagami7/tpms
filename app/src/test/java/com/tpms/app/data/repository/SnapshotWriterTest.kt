package com.tpms.app.data.repository

import com.tpms.app.data.persistence.LastKnownSnapshotStore
import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.TireSensor
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SnapshotWriterTest {

    private val log = recordingLog()
    private val writes = mutableListOf<String>()
    private var failing = false
    private val store = mockk<LastKnownSnapshotStore>().also { store ->
        coEvery { store.save(any(), any(), any()) } answers {
            if (failing) throw IllegalStateException("io")
            writes += firstArg<Map<String, TireSensor>>().values.joinToString { "${it.id} ${it.pressureKpa.toInt()}" }
        }
        coEvery { store.clear() } answers { writes += "clear" }
    }

    private fun TestScope.writer() = SnapshotWriter(store, log, backgroundScope)

    private fun SnapshotWriter.request(kpa: Int, alert: AlertType? = null) =
        request(mapOf("FL" to sensor("A", kpa.toFloat(), 1L, alert)), null, 1L)

    @Test
    fun steadyRepeatsAreHeldAndOnlyTheNewestWrittenAfter15s() = runTest {
        val writer = writer()
        writer.request(230)
        runCurrent()
        writer.request(231)
        runCurrent()
        writer.request(232)
        runCurrent()
        assertEquals(listOf("A 230"), writes)
        advanceTimeBy(14_999L)
        runCurrent()
        assertEquals(listOf("A 230"), writes)
        advanceTimeBy(2L)
        runCurrent()
        assertEquals(listOf("A 230", "A 232"), writes)
    }

    @Test
    fun anAlertChangeIsWrittenAtOnce() = runTest {
        val writer = writer()
        writer.request(230)
        runCurrent()
        writer.request(200, AlertType.LOW_PRESSURE)
        runCurrent()
        assertEquals(listOf("A 230", "A 200"), writes)
    }

    @Test
    fun aClearIsWrittenAtOnceAndHoldsNothing() = runTest {
        val writer = writer()
        writer.request(230)
        runCurrent()
        writer.request(emptyMap(), null, 2L)
        runCurrent()
        writer.request(230)
        runCurrent()
        assertEquals(listOf("A 230", "clear", "A 230"), writes)
    }

    @Test
    fun aSuccessRightAfterAFailedWriteIsNotHeld() = runTest {
        val writer = writer()
        failing = true
        writer.request(230)
        runCurrent()
        assertTrue(log.hasMessage("Snapshot write failed: io"))
        failing = false
        writer.request(231)
        runCurrent()
        assertEquals(listOf("A 231"), writes)
    }
}
