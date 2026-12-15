package com.tpms.app.domain

import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.TireSensor
import com.tpms.app.domain.model.TpmsState

/** The monitoring state the placed wheels produce. Pure. */
object WheelsState {

    /**
     * Connected with the [wheels] (slot → sensor, slot order), or Alert naming the worst wheel: the
     * highest level, then type ([AlertRank]); ties keep slot order. A missing level counts as ATTENTION.
     */
    fun of(wheels: Map<String, TireSensor>, timestampMs: Long): TpmsState {
        val sensorList = wheels.values.toList()
        val connected = TpmsState.Connected(sensorList, timestampMs)
        val alerting = sensorList.filter { it.isAlert }.maxWithOrNull { a, b ->
            AlertRank.compare(
                a.alertType!! to (a.alertLevel ?: AlertLevel.ATTENTION),
                b.alertType!! to (b.alertLevel ?: AlertLevel.ATTENTION)
            )
        }
        val type = alerting?.alertType ?: return connected
        return TpmsState.Alert(sensor = alerting, type = type, previousState = connected)
    }
}
