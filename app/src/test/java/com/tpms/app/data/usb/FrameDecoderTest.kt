package com.tpms.app.data.usb

import com.tpms.app.data.usb.protocol.Aa55AuxFrame
import com.tpms.app.data.usb.protocol.Aa55SerialProtocol
import com.tpms.app.domain.AlertTracker
import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.AlertThresholds
import com.tpms.app.domain.model.DongleProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameDecoderTest {

    private val frames = Aa55SerialProtocol()
    private val settings = DecodeSettings()

    @Test
    fun aa55_readingIsReportedOnlyAfterRepeat() {
        val decoder = FrameDecoder(DongleProtocol.SERIAL_AA55)
        val frame = frames.buildTireStateFrame(tireId = 0x00, pressureRaw = 70, tempRaw = 70)

        assertTrue(decoder.decode(frame, 0L, settings).sensors.isEmpty())
        assertEquals("FL", decoder.decode(frame, 500L, settings).sensors.single().id)
    }

    @Test
    fun aa55_leavesAlertsToTheRepository() {
        val decoder = FrameDecoder(DongleProtocol.SERIAL_AA55)
        // 30 * 3.44 = 103 kPa, well below any low-pressure threshold
        val frame = frames.buildTireStateFrame(tireId = 0x01, pressureRaw = 30, tempRaw = 70)

        decoder.decode(frame, 0L, settings)
        val sensor = decoder.decode(frame, 500L, settings).sensors.single()

        assertNull(sensor.alertType)
    }

    @Test
    fun aa55_keepsNoSignalFlag() {
        val decoder = FrameDecoder(DongleProtocol.SERIAL_AA55)
        val frame = frames.buildTireStateFrame(tireId = 0x10, pressureRaw = 70, tempRaw = 70, status = 0x20)

        decoder.decode(frame, 0L, settings)
        assertTrue(decoder.decode(frame, 500L, settings).sensors.single().flags.noSignal)
    }

    @Test
    fun aa55_passesSpareReadingsOnToWheelAssignment() {
        val decoder = FrameDecoder(DongleProtocol.SERIAL_AA55)
        val spare = frames.buildTireStateFrame(tireId = 0x05, pressureRaw = 70, tempRaw = 70)

        decoder.decode(spare, 0L, settings)
        assertEquals("SP", decoder.decode(spare, 500L, settings).sensors.single().id)
    }

    @Test
    fun aa55_dropsSparePlaceholderBelowMinLivePressure() {
        val decoder = FrameDecoder(DongleProtocol.SERIAL_AA55)
        // 16 * 3.44 = 55 kPa: the receiver's placeholder for an empty slot 05
        val placeholder = frames.buildTireStateFrame(tireId = 0x05, pressureRaw = 16, tempRaw = 16)

        decoder.decode(placeholder, 0L, settings)
        assertTrue(decoder.decode(placeholder, 500L, settings).sensors.isEmpty())
    }

    @Test
    fun aa55_flatSpareIsShownOnceTheReceiverReportedItsSensor() {
        val decoder = FrameDecoder(DongleProtocol.SERIAL_AA55)
        // Answer to the ID query: slot 05 holds sensor 123456 (checksum = XOR of the bytes before it).
        val spareId = byteArrayOf(0x55, 0xAA.toByte(), 0x09, 0x05, 0x12, 0x34, 0x56, 0x05, 0x86.toByte())
        assertEquals(listOf(Aa55AuxFrame.SensorId("SP", "12345605")), decoder.decode(spareId, 0L, settings).auxFrames)

        val flat = frames.buildTireStateFrame(tireId = 0x05, pressureRaw = 16, tempRaw = 70)
        decoder.decode(flat, 1_000L, settings)
        assertEquals("SP", decoder.decode(flat, 1_500L, settings).sensors.single().id)
    }

    @Test
    fun aa55_returnsSensorIdFrames() {
        val decoder = FrameDecoder(DongleProtocol.SERIAL_AA55)
        val emptySpare = byteArrayOf(0x55, 0xAA.toByte(), 0x09, 0x05, 0x00, 0x00, 0x00, 0x05, 0xF6.toByte())

        val result = decoder.decode(emptySpare, 0L, settings)

        assertEquals(listOf(Aa55AuxFrame.SensorId("SP", null)), result.auxFrames)
    }

    @Test
    fun hid_punctureReachesFaultWhilePressureStillFalls() {
        val decoder = FrameDecoder(DongleProtocol.HID_GENERIC)
        val tracker = AlertTracker()
        val thresholds = AlertThresholds(lowPressureKpa = 184f) // 80 % of a 230 kPa target
        fun hidFrame(kpa: Int) = byteArrayOf(
            0x01, 0x00, ((kpa * 10) and 0xFF).toByte(), ((kpa * 10) shr 8).toByte(), 0x14, 0x50
        )
        decoder.decode(hidFrame(230), 0L, settings)
        decoder.decode(hidFrame(230), 60_000L, settings)

        // A puncture: one transmission every 10 s, 30 kPa lower each time, down to 50 kPa.
        var faultAtMs: Long? = null
        listOf(200, 170, 140, 110, 80, 50).forEachIndexed { i, kpa ->
            val at = 70_000L + i * 10_000L
            decoder.decode(hidFrame(kpa), at, settings).sensors.forEach { sensor ->
                if (tracker.apply(sensor, thresholds).alertLevel == AlertLevel.FAULT && faultAtMs == null) faultAtMs = at
            }
        }

        // Before the tyre is empty, not once the pressure has settled.
        assertTrue("no FAULT during the fall", faultAtMs != null && faultAtMs!! <= 100_000L)
    }

    @Test
    fun handshake_sendsHeartbeatAndIdQueryForSerialProtocols() {
        val expected = listOf(
            listOf(0x55, 0xAA, 0x06, 0x19, 0x00, 0xE0),
            listOf(0x55, 0xAA, 0x06, 0x07, 0x00, 0xFE),
        )
        for (protocol in listOf(DongleProtocol.SERIAL_AA55, DongleProtocol.DEELIFE)) {
            val handshake = FrameDecoder(protocol).handshakeFrames()
            assertEquals(expected, handshake.map { frame -> frame.map { it.toInt() and 0xFF } })
        }
        assertTrue(FrameDecoder(DongleProtocol.HID_GENERIC).handshakeFrames().isEmpty())
    }

    @Test
    fun hid_readingIsConfirmedToo() {
        val decoder = FrameDecoder(DongleProtocol.HID_GENERIC)
        val report = byteArrayOf(0x01, 0x00, 0xD8.toByte(), 0x09, 0x1E, 0x55) // 0x09D8 = 2520 → 252.0 kPa

        assertTrue(decoder.decode(report, 0L, settings).sensors.isEmpty())
        assertEquals(252.0f, decoder.decode(report, 500L, settings).sensors.single().pressureKpa, 0.01f)
    }
}
