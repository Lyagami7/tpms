package com.tpms.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Retry of a refused boot start, from [BootStartScheduler]'s alarm. Not exported (unlike
 * [BootReceiver], which has to hear other apps' ACC broadcasts), so no other app can start the
 * service through it.
 */
class DelayedBootStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BootStartScheduler.ACTION_DELAYED_START) return
        val attempt = intent.getIntExtra(BootStartScheduler.EXTRA_ATTEMPT, 0)
        BootReceiver.startWithRetry(context, attempt, event = intent.action.orEmpty())
    }
}
