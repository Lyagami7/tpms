package com.tpms.app

import com.tpms.app.data.usb.DecodeSettings
import com.tpms.app.data.usb.FrameDecoder
import com.tpms.app.data.usb.protocol.Aa55SerialProtocol
import com.tpms.app.domain.AlertPresentation
import com.tpms.app.domain.AlertTracker
import com.tpms.app.domain.PressureTarget
import com.tpms.app.domain.SpikeGuard
import com.tpms.app.domain.WheelAssignment
import com.tpms.app.domain.WheelLayout
import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.DongleProtocol
import com.tpms.app.domain.model.TireSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A puncture from the receiver's bytes to the red window: the repository's path without Android —
 * decoder, spike guard (repeating receivers only), alert rules, wheel placement — and the
 * presentation the alert coordinator executes.
 */
class PunctureEndToEndTest {

    private class Pipeline(protocol: DongleProtocol) {
        private val decoder = FrameDecoder(protocol)
        private val streaming = protocol != DongleProtocol.HID_GENERIC
        private val spikeGuard = SpikeGuard()
        private val tracker = AlertTracker()
        private val thresholds = PressureTarget.thresholds(TARGET_KPA)
        private val seen = LinkedHashMap<String, TireSensor>()
        private var state = AlertPresentation.State()

        var wheels: Map<String, TireSensor> = emptyMap()
            private set

        /** Decodes [chunks] received at [now] and runs one presentation step. */
        fun receive(chunks: List<ByteArray>, now: Long): AlertPresentation.Plan {
            for (chunk in chunks) {
                for (reading in decoder.decode(chunk, now, DecodeSettings()).sensors) {
                    val accepted = if (streaming) spikeGuard.offer(reading, seen[reading.id]) ?: continue else reading
                    seen[accepted.id] = tracker.apply(accepted, thresholds)
                }
            }
            wheels = WheelAssignment.assign(seen, wheelMapping = emptyMap(), showSpareWheel = false)
            val input = AlertPresentation.Input(
                wheels = wheels.values.mapNotNull(AlertPresentation::wheelAlertOf),
                live = true,
                monitoringBlind = false,
                screenOn = true,
                nowMs = now
            )
            val (next, plan) = AlertPresentation.step(state, input)
            state = next
            return plan
        }
    }

    @Test
    fun aa55_punctureOpensTheRedWindowWithAFaultSignalWithinAMinute() {
        val frames = Aa55SerialProtocol()
        val steadyRaw = Math.round(TARGET_KPA / Aa55SerialProtocol.PRESSURE_SCALE_KPA)
        val flatRaw = Math.round(FLAT_KPA / Aa55SerialProtocol.PRESSURE_SCALE_KPA)
        val tempRaw = 20 + Aa55SerialProtocol.TEMP_OFFSET
        fun chunk(flRaw: Int): List<ByteArray> = listOf(
            AA55_TIRES.map { tire -> frames.buildTireStateFrame(tire, if (tire == AA55_FL) flRaw else steadyRaw, tempRaw) }
                .reduce { all, frame -> all + frame }
        )

        // The receiver repeats every slot once a second.
        assertPunctureAlarm(Pipeline(DongleProtocol.SERIAL_AA55), "FL", periodMs = 1_000L) { flat ->
            chunk(if (flat) flatRaw else steadyRaw)
        }
    }

    @Test
    fun hid_punctureOpensTheRedWindowWithAFaultSignalWithinAMinute() {
        fun report(id: Int, kpa: Float): ByteArray {
            val raw = Math.round(kpa * 10)
            return byteArrayOf(id.toByte(), 0x00, (raw and 0xFF).toByte(), (raw shr 8).toByte(), 20, 80)
        }

        // A HID dongle forwards each transmission once; every sensor transmits every 20 s here.
        assertPunctureAlarm(Pipeline(DongleProtocol.HID_GENERIC), "SENSOR_01", periodMs = 20_000L) { flat ->
            (1..4).map { id -> report(id, if (flat && id == 1) FLAT_KPA else TARGET_KPA) }
        }
    }

    /**
     * Five steady minutes without any alert, then the front-left tyre ([flKey]) reads [FLAT_KPA]:
     * the red window must open, unacknowledged, with the fault signal within [ALARM_WITHIN_MS].
     */
    private fun assertPunctureAlarm(
        pipeline: Pipeline,
        flKey: String,
        periodMs: Long,
        chunks: (flat: Boolean) -> List<ByteArray>
    ) {
        val fallAt = 5 * 60_000L
        for (now in 0L until fallAt step periodMs) {
            val plan = pipeline.receive(chunks(false), now)
            assertNull("window while steady at $now", plan.window)
            assertNull("signal while steady at $now", plan.sound)
        }
        assertEquals(WheelLayout.ORDER, pipeline.wheels.keys.toList())

        var alarmAt: Long? = null
        var now = fallAt
        while (alarmAt == null && now <= fallAt + 2 * ALARM_WITHIN_MS) {
            val plan = pipeline.receive(chunks(true), now)
            val first = plan.window?.firstOrNull()
            if (plan.sound == AlertPresentation.Sound.FAULT && plan.windowUnacknowledged &&
                first != null && first.key == flKey && first.level == AlertLevel.FAULT
            ) {
                alarmAt = now
            }
            now += periodMs
        }
        assertNotNull("no red window with a fault signal after the puncture", alarmAt)
        val delay = alarmAt!! - fallAt
        assertTrue("alarm $delay ms after the first flat frame", delay <= ALARM_WITHIN_MS)
    }

    private companion object {
        const val TARGET_KPA = 230f
        const val FLAT_KPA = 50f
        const val ALARM_WITHIN_MS = 60_000L
        const val AA55_FL = 0x00
        val AA55_TIRES = listOf(AA55_FL, 0x01, 0x10, 0x11)
    }
}
