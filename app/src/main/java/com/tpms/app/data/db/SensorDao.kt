package com.tpms.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface SensorDao {

    @Insert
    suspend fun insert(reading: SensorReading)

    /** The first [limit] readings of [sensorId] taken between [from] and [to], oldest first. */
    @Query(
        "SELECT * FROM sensor_readings WHERE sensorId = :sensorId AND timestamp BETWEEN :from AND :to " +
            "ORDER BY timestamp ASC LIMIT :limit"
    )
    suspend fun readingsBetween(sensorId: String, from: Long, to: Long, limit: Int): List<SensorReading>

    @Query("DELETE FROM sensor_readings WHERE timestamp < :before")
    suspend fun deleteOlderThan(before: Long)
}
