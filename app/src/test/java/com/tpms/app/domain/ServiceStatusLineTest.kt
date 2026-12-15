package com.tpms.app.domain

import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.TireSensor
import com.tpms.app.domain.model.TpmsState
import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceStatusLineTest {

    private fun line(
        state: TpmsState = TpmsState.Connected(emptyList(), 0L),
        isReconnecting: Boolean = false,
        protocol: String? = "AA55",
        dongle: String? = "1a86:7523",
        frameAgeSec: Long? = 3L,
        validAgeSec: Long? = 125L,
        protocolUnhealthy: Boolean = false,
        coarse: Boolean = false
    ) = ServiceStatusLine.format(
        state = state,
        isReconnecting = isReconnecting,
        protocol = protocol,
        dongle = dongle,
        frameAgeSec = frameAgeSec,
        validAgeSec = validAgeSec,
        protocolUnhealthy = protocolUnhealthy,
        lastScreen = "main",
        health = "health=ok",
        coarse = coarse
    )

    @Test
    fun exactAges() {
        assertEquals(
            "connected · AA55 · 1a86:7523 · frame 3s ago · valid 125s ago · screen main · health=ok",
            line()
        )
    }

    @Test
    fun coarseAges() {
        assertEquals(
            "connected · AA55 · 1a86:7523 · frame <10s ago · valid 2m ago · screen main · health=ok",
            line(coarse = true)
        )
    }

    @Test
    fun nothingOpenNothingReceived() {
        assertEquals(
            "disconnected · no protocol · no dongle · frame never · valid never · screen main · health=ok",
            line(state = TpmsState.Disconnected, protocol = null, dongle = null, frameAgeSec = null, validAgeSec = null)
        )
    }

    @Test
    fun stateLabelsAndProtocolWarning() {
        assertEquals("reconnecting", line(state = TpmsState.Disconnected, isReconnecting = true).substringBefore(" ·"))
        assertEquals("connecting", line(state = TpmsState.Connecting(0)).substringBefore(" ·"))
        val alert = TpmsState.Alert(
            sensor = TireSensor(
                id = "A", pressureKpa = 100f, temperatureCelsius = 20f, batteryPercent = null,
                alertType = AlertType.LOW_PRESSURE, timestamp = 0L
            ),
            type = AlertType.LOW_PRESSURE,
            previousState = null
        )
        assertEquals("alert", line(state = alert).substringBefore(" ·"))
        assertEquals(
            "connected · AA55 · 1a86:7523 · frame 3s ago · valid 125s ago protocol_warn · screen main · health=ok",
            line(protocolUnhealthy = true)
        )
    }
}
