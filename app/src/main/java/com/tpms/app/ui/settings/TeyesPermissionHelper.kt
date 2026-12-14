package com.tpms.app.ui.settings

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import com.tpms.app.R
import com.tpms.app.TpmsApplication
import com.tpms.app.startup.HeadUnitDetection
import com.tpms.app.startup.HeadUnitDetector
import com.tpms.app.startup.HeadUnitPlatform
import com.tpms.app.startup.HeadUnitProfile

object TeyesPermissionHelper {

    private const val FRONTAPP_PACKAGE = "ru.fytmods.frontapp"
    private const val FYT_MS_PACKAGE = "com.syu.ms"

    private val TEYES_SETTINGS_PACKAGES = listOf(
        FYT_MS_PACKAGE,
        "com.teyes.settings",
        "com.android.settings"
    )

    fun openAppDetails(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        if (tryStart(context, intent)) return
        if (HeadUnitDetection.profile(context).isFyt && openTeyesSettings(context)) return
        showManualHint(context, R.string.settings_teyes_manual_app)
    }

    fun openBatteryOptimization(context: Context) {
        if (HeadUnitDetection.profile(context).isFyt) {
            if (openTeyesSettings(context)) return
        }
        // The direct "allow" dialog (ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) needs a permission
        // the app does not hold (Play policy); without it Settings finishes silently. Open the list.
        if (tryStart(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return
        if (openTeyesSettings(context)) return
        showManualHint(context, R.string.settings_teyes_manual_battery)
    }

    fun openNotificationSettings(context: Context) {
        if (HeadUnitDetection.profile(context).isFyt && openTeyesSettings(context)) return
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
        }
        if (tryStart(context, intent)) return
        if (openTeyesSettings(context)) return
        showManualHint(context, R.string.settings_teyes_manual_notifications)
    }

    /**
     * System settings of the alert channel (sound, vibration, importance are owned by the channel).
     * Falls back to the app notification settings if the channel screen can't be resolved.
     */
    fun openAlertChannelSettings(context: Context) {
        val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, TpmsApplication.CHANNEL_ALERT)
        }
        if (tryStart(context, channelIntent)) return
        val appIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        if (tryStart(context, appIntent)) return
        showManualHint(context, R.string.settings_teyes_manual_notifications)
    }

    fun openOverlaySettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        if (tryStart(context, intent)) return
        if (openTeyesSettings(context)) return
        showManualHint(context, R.string.settings_teyes_manual_overlay)
    }

    /** Android 14+: the per-app "full-screen notifications" switch, else the app's notification settings. */
    fun openFullScreenIntentSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                Uri.parse("package:${context.packageName}")
            )
            if (tryStart(context, intent)) return
        }
        openNotificationSettings(context)
    }

    /** Opens installed FrontApp or Play Store listing. */
    fun openFrontApp(context: Context): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(FRONTAPP_PACKAGE)
        if (launch != null && tryStart(context, launch)) return true
        return tryStart(
            context,
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/apps/details?id=$FRONTAPP_PACKAGE")
            )
        )
    }

    /**
     * Where the head unit's own steps are done: the FYT menu, Microntek's BootControl when installed,
     * otherwise the system settings.
     */
    fun openHeadUnitSettings(context: Context, profile: HeadUnitProfile): Boolean {
        if (profile.isFyt) return openTeyesSettings(context)
        if (profile.platform == HeadUnitPlatform.MTCD) {
            packageLaunchIntent(context, HeadUnitDetector.MICRONTEK_BOOT_CONTROL)?.let { if (tryStart(context, it)) return true }
        }
        return tryStart(context, Intent(Settings.ACTION_SETTINGS))
    }

    /** FYT/Teyes system settings (autostart, apps, general). */
    fun openTeyesSettings(context: Context): Boolean {
        val candidates = buildList {
            addAll(TEYES_SETTINGS_PACKAGES.mapNotNull { packageLaunchIntent(context, it) })
            add(componentIntent(FYT_MS_PACKAGE, "com.syu.ms.Settings"))
            add(componentIntent(FYT_MS_PACKAGE, "com.syu.ms.setting.MainActivity"))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        return candidates.any { tryStart(context, it) }
    }

    private fun packageLaunchIntent(context: Context, packageName: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(packageName)

    private fun componentIntent(packageName: String, className: String): Intent =
        Intent().setComponent(ComponentName(packageName, className))

    private fun tryStart(context: Context, intent: Intent): Boolean {
        val launchIntent = Intent(intent)
        if (context !is Activity) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (context.packageManager.resolveActivity(launchIntent, 0) == null) return false
        return runCatching {
            context.startActivity(launchIntent)
            true
        }.getOrDefault(false)
    }

    private fun showManualHint(context: Context, messageRes: Int) {
        Toast.makeText(context, context.getString(messageRes), Toast.LENGTH_LONG).show()
    }
}
