package com.tpms.app.domain

import com.tpms.app.domain.model.TpmsState

/**
 * One-line service status for the diagnostic report (exact ages) and, `coarse`, for the persistent
 * notification: ages as [CoarseAge], so the line changes only every ten seconds or more and the
 * notification is not re-posted every second. Pure.
 */
object ServiceStatusLine {

    /**
     * @param protocol display name of the open session's protocol, null = none
     * @param dongle VID:PID of the open session, null = none
     * @param frameAgeSec seconds since the last bytes, null = never
     * @param validAgeSec seconds since the last valid frame, null = never
     * @param health the service health part, already in the same (coarse or exact) form
     */
    fun format(
        state: TpmsState,
        isReconnecting: Boolean,
        protocol: String?,
        dongle: String?,
        frameAgeSec: Long?,
        validAgeSec: Long?,
        protocolUnhealthy: Boolean,
        lastScreen: String,
        health: String,
        coarse: Boolean
    ): String {
        fun age(seconds: Long): String = if (coarse) CoarseAge.format(seconds) else "${seconds}s"
        val frameAge = frameAgeSec?.let { "${age(it)} ago" } ?: "never"
        val validAge = validAgeSec?.let { "${age(it)} ago" } ?: "never"
        val stateLabel = when (state) {
            is TpmsState.Disconnected -> if (isReconnecting) "reconnecting" else "disconnected"
            is TpmsState.Connecting -> "connecting"
            is TpmsState.Connected -> "connected"
            is TpmsState.Alert -> "alert"
        }
        val protocolWarn = if (protocolUnhealthy) " protocol_warn" else ""
        return "$stateLabel · ${protocol ?: "no protocol"} · ${dongle ?: "no dongle"} · frame $frameAge · " +
            "valid $validAge$protocolWarn · screen $lastScreen · $health"
    }
}
