package com.tpms.app.data.repository

import com.tpms.app.domain.RecoveryState
import com.tpms.app.domain.UsbFault
import com.tpms.app.domain.UsbPermissionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class FaultStatesTest {

    private val published = Collections.synchronizedList(mutableListOf<UsbFault>())
    private val faults = FaultStates { published += it }

    @Test
    fun updateRecoveryStoresAndReturnsTheNewState() {
        val next = faults.updateRecovery { it.copy(silentSessions = it.silentSessions + 1) }
        assertEquals(RecoveryState(silentSessions = 1), next)
        assertEquals(next, faults.recovery)
    }

    @Test
    fun theFaultsArePublishedMerged() {
        faults.updateRecovery { it.copy(fault = UsbFault.DONGLE_SILENT) }
        assertEquals(UsbFault.DONGLE_SILENT, faults.usbFault.value)
        // A missing permission outranks a silent dongle...
        faults.decideUsbPermission({ it.copy(fault = true) }, { it })
        assertEquals(UsbFault.NO_PERMISSION, faults.usbFault.value)
        // ...a stuck reader outranks both.
        faults.updateRecovery { it.copy(fault = UsbFault.USB_STUCK) }
        assertEquals(UsbFault.USB_STUCK, faults.usbFault.value)
        faults.updateRecovery { RecoveryState() }
        assertEquals(UsbFault.NO_PERMISSION, faults.usbFault.value)
        faults.decideUsbPermission({ UsbPermissionState() }, { it })
        assertNull(faults.usbFault.value)
        // Only faults are reported, not their clearing.
        assertEquals(
            listOf(UsbFault.DONGLE_SILENT, UsbFault.NO_PERMISSION, UsbFault.USB_STUCK, UsbFault.NO_PERMISSION),
            published
        )
    }

    @Test
    fun anUnchangedFaultIsNotPublishedAgain() {
        faults.updateRecovery { it.copy(fault = UsbFault.DONGLE_SILENT) }
        faults.updateRecovery { it.copy(silentSessions = 3) }
        assertEquals(listOf(UsbFault.DONGLE_SILENT), published)
    }

    @Test
    fun aLostRaceDecidesAgainFromTheWinningState() {
        var attempts = 0
        val decision = faults.decideRecovery({ state ->
            attempts++
            // Another writer gets in between the first decision and its store.
            if (attempts == 1) faults.updateRecovery { it.copy(stuckReaders = 5) }
            state.stuckReaders
        }) { RecoveryState(stuckReaders = it + 1) }
        assertEquals(2, attempts)
        assertEquals(5, decision)
        assertEquals(RecoveryState(stuckReaders = 6), faults.recovery)
    }

    @Test
    fun concurrentDecisionsMatchTheStatesTheyReplaced() {
        val threads = 8
        val perThread = 2_000
        val start = CountDownLatch(1)
        val decisions = Collections.synchronizedList(mutableListOf<Int>())
        val permissionDecisions = Collections.synchronizedList(mutableListOf<Long>())
        val workers = (0 until threads).map { index ->
            thread {
                start.await()
                repeat(perThread) {
                    // Each decision is the counter it saw; the stored state is that counter + 1. If a
                    // decision were not the one of the winning state, two would repeat or one go missing.
                    decisions += faults.decideRecovery({ it.silentSessions }) { RecoveryState(silentSessions = it + 1) }
                    if (index % 2 == 0) {
                        permissionDecisions += faults.decideUsbPermission({ it.firstSeenMs }) { UsbPermissionState(firstSeenMs = it + 1) }
                    }
                }
            }
        }
        start.countDown()
        workers.forEach { it.join() }
        val total = threads * perThread
        assertEquals((0 until total).toList(), decisions.sorted())
        assertEquals(RecoveryState(silentSessions = total), faults.recovery)
        val permissionTotal = threads / 2 * perThread
        assertEquals((0L until permissionTotal).toList(), permissionDecisions.sorted())
        assertEquals(UsbPermissionState(firstSeenMs = permissionTotal.toLong()), faults.usbPermission)
    }
}
