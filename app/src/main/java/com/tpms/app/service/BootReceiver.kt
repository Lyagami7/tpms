package com.tpms.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.tpms.app.di.UsbReceiverEntryPoint
import dagger.hilt.android.EntryPointAccessors

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action in ACC_ACTIONS) {
            Log.i(TAG, "ACC event: $action (log only)")
            EntryPointAccessors.fromApplication(context.applicationContext, UsbReceiverEntryPoint::class.java)
                .debugLog()
                .info(TAG, "ACC event: $action (log only)")
            return
        }
        if (action != Intent.ACTION_BOOT_COMPLETED) return
        startWithRetry(context, attempt = 0, event = action)
    }

    companion object {
        private const val TAG = "BootReceiver"

        /**
         * Starts the monitoring service; if the system refuses, schedules the next delayed attempt
         * ([BootStartScheduler], delivered to [DelayedBootStartReceiver]).
         */
        fun startWithRetry(context: Context, attempt: Int, event: String) {
            val debugLog = EntryPointAccessors.fromApplication(
                context.applicationContext,
                UsbReceiverEntryPoint::class.java
            ).debugLog()
            debugLog.info(TAG, "Boot event: $event attempt=$attempt — starting TPMS service")
            val started = runCatching { TpmsMonitorService.start(context) }
                .onFailure { Log.w(TAG, "Foreground service start failed on boot", it) }
                .getOrDefault(false)
            if (started) {
                BootStartScheduler.cancel(context)
                return
            }
            val nextAttempt = attempt + 1
            if (nextAttempt < BootStartScheduler.maxAttempts()) {
                debugLog.warn(TAG, "Boot start refused — scheduling retry #$nextAttempt")
                BootStartScheduler.scheduleDelayedStart(context, nextAttempt)
            } else {
                debugLog.error(TAG, "Boot start refused after ${BootStartScheduler.maxAttempts()} attempts")
            }
        }

        /**
         * Head unit ACC / wake / quick-boot broadcasts; only logged to see which ones the hardware sends
         * (a live process wakes on SCREEN_ON anyway; a force-stopped one gets none of them).
         * FYT/Teyes, MTK, Microntek MTCD, PX3 (research teyes-acc-broadcasts).
         */
        val ACC_ACTIONS = setOf(
            "com.fyt.boot.ACCON",
            "com.glsx.boot.ACCON",
            "android.intent.action.ACTION_MT_COMMAND_SLEEP_OUT",
            "android.intent.action.QUICKBOOT_POWERON",
            "android.intent.action.ACTION_BOOT_IPO",
            "com.microntek.startApp",
            "com.cayboy.action.ACC_ON",
            "com.carboy.action.ACC_ON"
        )
    }
}
