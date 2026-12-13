package com.tpms.app.domain

import com.tpms.app.domain.model.TireSensor
import kotlin.math.abs

/**
 * Holds back a reading that jumps far from the last accepted one until it is confirmed, for
 * receivers that repeat their slot cache (AA55/Deelife): there one bad transmission is repeated for
 * a minute and passes the decoder's "two identical frames" check. A HID dongle forwards each
 * transmission once and its decoder already wants a second, close transmission.
 *
 * A jump ([JUMP_KPA] / [JUMP_C]) is accepted when it holds for [CONFIRM_MS], when the next value
 * keeps going the same way (a tyre really losing air), or at once with the receiver's leak flag. A
 * value back near the accepted one before that makes it a spike: dropped and counted
 * ([spikeCount]); [FAULTY_SPIKES] of them in one session mark the sensor faulty. Not thread-safe:
 * the repository calls it under its lock.
 */
class SpikeGuard {

    private data class Pending(val reading: TireSensor, val sinceMs: Long)

    private val pending = HashMap<String, Pending>()
    private val spikes = HashMap<String, Int>()

    /** [reading] when it may be shown, else null (held back or dropped). [accepted] = the last accepted reading. */
    fun offer(reading: TireSensor, accepted: TireSensor?): TireSensor? {
        val id = reading.id
        if (accepted == null || reading.flags.leak || reading.flags.noSignal) {
            pending.remove(id)
            return reading
        }
        val held = pending[id]
        if (held == null) {
            if (!jumped(accepted, reading)) return reading
            pending[id] = Pending(reading, reading.timestamp)
            return null
        }
        return when {
            close(reading, accepted) -> {
                pending.remove(id)
                spikes[id] = (spikes[id] ?: 0) + 1
                reading
            }
            close(reading, held.reading) -> {
                if (reading.timestamp - held.sinceMs >= CONFIRM_MS) {
                    pending.remove(id)
                    reading
                } else {
                    null
                }
            }
            continues(accepted, held.reading, reading) -> {
                pending.remove(id)
                reading
            }
            else -> {
                pending[id] = Pending(reading, reading.timestamp)
                null
            }
        }
    }

    fun spikeCount(id: String): Int = spikes[id] ?: 0

    fun isFaulty(id: String): Boolean = spikeCount(id) >= FAULTY_SPIKES

    /** A new session: nothing held, no spikes counted. */
    fun reset() {
        pending.clear()
        spikes.clear()
    }

    private fun jumped(a: TireSensor, b: TireSensor): Boolean =
        abs(a.pressureKpa - b.pressureKpa) >= JUMP_KPA || abs(a.temperatureCelsius - b.temperatureCelsius) >= JUMP_C

    private fun close(a: TireSensor, b: TireSensor): Boolean =
        abs(a.pressureKpa - b.pressureKpa) <= CLOSE_KPA && abs(a.temperatureCelsius - b.temperatureCelsius) <= CLOSE_C

    /** The pressure moved on from [held] the way it jumped from [accepted]. */
    private fun continues(accepted: TireSensor, held: TireSensor, next: TireSensor): Boolean {
        val jump = held.pressureKpa - accepted.pressureKpa
        val step = next.pressureKpa - held.pressureKpa
        return jump * step > 0f && abs(step) > CLOSE_KPA
    }

    companion object {
        const val JUMP_KPA = 50f
        const val JUMP_C = 20f
        const val CLOSE_KPA = 7f
        const val CLOSE_C = 2f
        const val CONFIRM_MS = 30_000L
        const val FAULTY_SPIKES = 3
    }
}
