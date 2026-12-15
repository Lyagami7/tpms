package com.tpms.app.data.repository

import com.tpms.app.domain.RecoveryState
import com.tpms.app.domain.UsbFault
import com.tpms.app.domain.UsbPermissionPolicy
import com.tpms.app.domain.UsbPermissionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Session recovery state, USB permission state and the USB fault they publish together. Every
 * write is a compare-and-set: the session loop thread, the main thread and receivers race.
 *
 * @param onFaultPublished called with a newly published (non-null) fault, for the log
 */
class FaultStates(private val onFaultPublished: (UsbFault) -> Unit = {}) {

    /**
     * USB problem the user has to act on, shown in the header and the persistent notification:
     * the recovery fault and the permission fault merged by [UsbPermissionPolicy.publishedFault].
     */
    private val _usbFault = MutableStateFlow<UsbFault?>(null)
    val usbFault: StateFlow<UsbFault?> = _usbFault.asStateFlow()

    /**
     * Stuck readers and silent sessions seen by this process; outlives a service instance.
     * Written only through [updateRecovery] / [decideRecovery] (atomic: loop thread and main thread race).
     */
    private val _recovery = MutableStateFlow(RecoveryState())
    val recovery: RecoveryState get() = _recovery.value

    /**
     * USB permission of the dongle in the device list (auto-request bookkeeping + NO_PERMISSION).
     * Not recovery state: written only through [decideUsbPermission] (service loop, receivers, UI).
     */
    private val _usbPermission = MutableStateFlow(UsbPermissionState())
    val usbPermission: UsbPermissionState get() = _usbPermission.value

    /** Atomically replaces the recovery state with [transform] of it; [transform] must be pure (it may be retried). */
    fun updateRecovery(transform: (RecoveryState) -> RecoveryState): RecoveryState =
        decideRecovery(transform) { it }

    /**
     * Atomically applies the pure [decide] to the current recovery state and stores [stateOf] its
     * result. [decide] is retried if another writer got in first, so the returned decision is always
     * the one computed from the state it replaced.
     */
    fun <D> decideRecovery(decide: (RecoveryState) -> D, stateOf: (D) -> RecoveryState): D =
        decideAtomically(_recovery, decide, stateOf)

    /**
     * Atomically applies the pure [decide] to the current USB permission state and stores [stateOf]
     * its result; retried like [decideRecovery], so each request decision is made exactly once.
     */
    fun <D> decideUsbPermission(decide: (UsbPermissionState) -> D, stateOf: (D) -> UsbPermissionState): D =
        decideAtomically(_usbPermission, decide, stateOf)

    /**
     * Compare-and-set loop: [decide] on the current value of [flow], store [stateOf] the decision;
     * on a lost race start over from the newer value. Returns the decision of the winning attempt.
     */
    private fun <S, D> decideAtomically(flow: MutableStateFlow<S>, decide: (S) -> D, stateOf: (D) -> S): D {
        while (true) {
            val current = flow.value
            val decision = decide(current)
            if (flow.compareAndSet(current, stateOf(decision))) {
                publishUsbFault()
                return decision
            }
        }
    }

    /**
     * Brings [usbFault] in line with the current recovery and permission state. Loops until they
     * agree, so a writer that publishes after a newer write still ends on the newest fault, not its own.
     */
    private fun publishUsbFault() {
        while (true) {
            val fault = UsbPermissionPolicy.publishedFault(_recovery.value.fault, _usbPermission.value.fault)
            val published = _usbFault.value
            if (published == fault) return
            if (_usbFault.compareAndSet(published, fault)) {
                fault?.let(onFaultPublished)
            }
        }
    }
}
