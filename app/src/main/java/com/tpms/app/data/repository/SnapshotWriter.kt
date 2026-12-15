package com.tpms.app.data.repository

import com.tpms.app.data.persistence.LastKnownSnapshotStore
import com.tpms.app.data.usb.UsbDebugLog
import com.tpms.app.domain.SnapshotThrottle
import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.DongleProtocol
import com.tpms.app.domain.model.TireSensor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Writes the last-known snapshot of the wheels. [request] only queues (conflated: the newest request
 * wins), so it may be called under the repository's wheels lock; one collector on [scope] writes the
 * requests in order, off that lock, paced by [SnapshotThrottle].
 */
class SnapshotWriter(
    private val store: LastKnownSnapshotStore,
    private val log: UsbDebugLog,
    scope: CoroutineScope
) {
    /** Latest snapshot write (empty wheels = clear); conflated, written by one collector in order. */
    private val requests = MutableStateFlow<Request?>(null)

    /** Used only by the collector. */
    private val throttle = SnapshotThrottle<Set<Triple<String, AlertType?, AlertLevel?>>>()

    init {
        scope.launch {
            requests.filterNotNull().collect { write ->
                val key = write.alertKey()
                val written = runCatching {
                    if (key == null) store.clear() else store.save(write.wheels, write.protocol, write.savedAtMs)
                }.onFailure { log.warn("Repository", "Snapshot write failed: ${it.message}") }.isSuccess
                val now = System.currentTimeMillis()
                throttle.written(key, written, now)
                // Same `now` as `written`: a hold is the full interval (coerceIn only guards clock steps).
                val holdMs = throttle.holdMs(now)
                if (holdMs > 0L) {
                    withTimeoutOrNull(holdMs) {
                        requests.first { it != null && throttle.breaksHold(it.alertKey()) }
                    }
                }
            }
        }
    }

    /**
     * Queues a snapshot of [wheels] (slot → sensor; sensors off the wheels never reach it); no wheel
     * clears the stored snapshot. [savedAtMs] is the time the data was last confirmed live, so a
     * re-save after a settings change does not make old data look fresh. Never blocks.
     */
    fun request(wheels: Map<String, TireSensor>, protocol: DongleProtocol?, savedAtMs: Long) {
        requests.value = Request(wheels.values.associateBy { it.id }, protocol, savedAtMs)
    }

    /** One pending write of the last-known snapshot; empty [wheels] clears it. */
    private data class Request(
        val wheels: Map<String, TireSensor>,
        val protocol: DongleProtocol?,
        val savedAtMs: Long
    ) {
        /**
         * Which sensors are on the wheels and what alert each has (null = clear): a change is
         * written without delay. Computed by the collector, not where the request is made.
         */
        fun alertKey(): Set<Triple<String, AlertType?, AlertLevel?>>? =
            if (wheels.isEmpty()) null else wheels.values.mapTo(HashSet()) { Triple(it.id, it.alertType, it.alertLevel) }
    }
}
