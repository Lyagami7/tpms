package com.tpms.app.data.repository

import com.tpms.app.data.db.SensorDao
import com.tpms.app.data.db.SensorReading
import com.tpms.app.data.settings.SettingsStore
import com.tpms.app.data.usb.UsbDebugLog
import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.TireSensor
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow

/** In-memory [SensorDao]: records inserts, prunes and history reads. */
class FakeSensorDao : SensorDao {
    val inserted = mutableListOf<SensorReading>()
    val prunedBefore = mutableListOf<Long>()
    val historyReads = mutableListOf<String>()
    var history: Map<String, List<SensorReading>> = emptyMap()
    var failInsert: Throwable? = null

    override suspend fun insert(reading: SensorReading) {
        failInsert?.let { throw it }
        inserted += reading
    }

    override suspend fun readingsBetween(sensorId: String, from: Long, to: Long, limit: Int): List<SensorReading> {
        historyReads += sensorId
        return history[sensorId].orEmpty()
    }

    override suspend fun deleteOlderThan(before: Long) {
        prunedBefore += before
    }
}

/** A diagnostic log that records everything (plain JVM: no Android call on the logging path). */
fun recordingLog(): UsbDebugLog {
    val settings = mockk<SettingsStore>(relaxed = true)
    every { settings.diagnosticLogEnabled } returns MutableStateFlow(true)
    every { settings.debugToolsEnabled } returns MutableStateFlow(true)
    return UsbDebugLog(settings)
}

fun UsbDebugLog.hasMessage(prefix: String): Boolean = entries.value.any { it.message.startsWith(prefix) }

fun sensor(id: String, kpa: Float, at: Long, alert: AlertType? = null, label: String = "") = TireSensor(
    id = id, label = label, pressureKpa = kpa, temperatureCelsius = 20f, batteryPercent = null,
    alertType = alert, timestamp = at, alertLevel = alert?.let { AlertLevel.ATTENTION }
)

fun historyRow(id: String, kpa: Float) = SensorReading(
    sensorId = id, pressureKpa = kpa, temperatureCelsius = 20f, batteryPercent = null, alertType = null, timestamp = 0L
)
