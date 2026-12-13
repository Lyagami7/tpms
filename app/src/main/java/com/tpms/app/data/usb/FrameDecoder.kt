package com.tpms.app.data.usb

import com.tpms.app.data.settings.SensorValidatorDefaults
import com.tpms.app.data.usb.protocol.Aa55AuxFrame
import com.tpms.app.data.usb.protocol.Aa55SerialProtocol
import com.tpms.app.data.usb.protocol.HidGenericProtocol
import com.tpms.app.domain.WheelLayout
import com.tpms.app.domain.model.DongleProtocol
import com.tpms.app.domain.model.TireSensor

/** Wheel placement (spare toggle, mapping) is not decoded here: the repository's WheelAssignment decides. */
data class DecodeSettings(
    val minLiveWheelPressureKpa: Float = SensorValidatorDefaults.MIN_LIVE_WHEEL_PRESSURE_KPA
)

data class DecodeResult(
    val sensors: List<TireSensor>,
    val auxFrames: List<Aa55AuxFrame> = emptyList(),
    /** Tyre state frames parsed from the chunk (before validation and confirmation), for acknowledgements. */
    val tireFrames: Int = 0
) {
    companion object {
        val EMPTY = DecodeResult(emptyList())
    }
}

/**
 * Turns raw USB chunks into validated, confirmed readings. Alerts are applied later, by the
 * repository, because they need history that outlives a connection.
 * Holds per-connection state (reassembly buffer, confirmation history): create one per open dongle.
 */
class FrameDecoder(
    val protocol: DongleProtocol,
    private val confirmation: ReadingConfirmationFilter = defaultConfirmation(protocol)
) {
    private val aa55 = Aa55SerialProtocol()
    private val hid = HidGenericProtocol()

    /** This session's AA55 receiver answered the ID query with a sensor in the spare slot. */
    private var spareHasSensor = false

    fun decode(raw: ByteArray, timestamp: Long, settings: DecodeSettings): DecodeResult {
        if (raw.isEmpty()) return DecodeResult.EMPTY
        val parsed: List<TireSensor>
        val aux: List<Aa55AuxFrame>
        when (protocol) {
            DongleProtocol.HID_GENERIC -> {
                parsed = listOfNotNull(hid.parse(raw, timestamp))
                aux = emptyList()
            }
            DongleProtocol.SERIAL_AA55, DongleProtocol.DEELIFE -> {
                parsed = aa55.feed(raw, timestamp)
                aux = aa55.drainAuxFrames()
            }
        }
        aux.filterIsInstance<Aa55AuxFrame.SensorId>()
            .lastOrNull { it.slot == WheelLayout.SPARE_SLOT }
            ?.let { spareHasSensor = it.sensorId != null }
        // The low-pressure guard only stands in for the receiver's empty-slot answer: once slot 05
        // reported a sensor id, a really flat spare is shown (and gets its alert).
        val minLiveKpa = if (spareHasSensor) 0f else settings.minLiveWheelPressureKpa
        val sensors = parsed
            .mapNotNull { SensorValidator.sanitize(it, minLiveKpa) }
            .mapNotNull { confirmation.offer(it) }
        return DecodeResult(sensors, aux, parsed.size)
    }

    /** The AA55 acknowledgement (`55 AA 06 00 00 F9`), null for HID. */
    fun ackFrame(): ByteArray? = when (protocol) {
        DongleProtocol.HID_GENERIC -> null
        DongleProtocol.SERIAL_AA55, DongleProtocol.DEELIFE -> aa55.buildFrame(ACK_COMMAND, 0x00)
    }

    companion object {
        private const val ACK_COMMAND = 0x00

        /** HID forwards each transmission once: see [ReadingConfirmationFilter.forHid]. */
        fun defaultConfirmation(protocol: DongleProtocol): ReadingConfirmationFilter = when (protocol) {
            DongleProtocol.HID_GENERIC -> ReadingConfirmationFilter.forHid()
            DongleProtocol.SERIAL_AA55, DongleProtocol.DEELIFE -> ReadingConfirmationFilter()
        }
    }

    /** Frames to send right after opening: heartbeat kick-start and sensor-ID query. */
    fun handshakeFrames(): List<ByteArray> = when (protocol) {
        DongleProtocol.HID_GENERIC -> emptyList()
        DongleProtocol.SERIAL_AA55, DongleProtocol.DEELIFE -> listOf(
            aa55.buildFrame(Aa55SerialProtocol.CMD_HEARTBEAT, 0x00),
            aa55.buildFrame(Aa55SerialProtocol.CMD_QUERY_ID, 0x00),
        )
    }
}
