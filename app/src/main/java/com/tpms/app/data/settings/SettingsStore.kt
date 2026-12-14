package com.tpms.app.data.settings

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.tpms.app.domain.AlertPresentation
import com.tpms.app.domain.AlertSoundRoute
import com.tpms.app.domain.ConnectionHealthPolicy
import com.tpms.app.domain.PressureCalibration
import com.tpms.app.domain.PressureTarget
import com.tpms.app.domain.WheelLayout
import com.tpms.app.domain.model.AlertThresholds
import com.tpms.app.domain.model.DongleProtocolMode
import com.tpms.app.domain.model.OverlayPosition
import com.tpms.app.domain.model.PressureUnit
import com.tpms.app.domain.model.SettingsUiMode
import com.tpms.app.domain.model.WidgetThemeMode
import com.tpms.app.startup.HeadUnitStep
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

// A corrupt (e.g. truncated) file is replaced by defaults instead of failing every start.
private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "tpms_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

data class TeyesChecklist(
    val autoStart: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val lockInRecents: Boolean = false,
    val bootCompleted: Boolean = false,
    val autoRunAwake: Boolean = false,
    val frontAppHome: Boolean = false
)

@Singleton
class SettingsStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * True once the stored values were applied, or the first read failed (the defaults stand then
     * while reading is retried). A corrupt file never gets here: the corruption handler replaces it.
     */
    private val loaded = MutableStateFlow(false)

    private val _pressureUnit = MutableStateFlow(PressureUnit.KPA)
    val pressureUnit = _pressureUnit.asStateFlow()

    private val _targetPressureKpa = MutableStateFlow(PressureTarget.DEFAULT_KPA)
    /** Recommended (placard) pressure; the alert limits follow from it ([PressureTarget]). */
    val targetPressureKpa = _targetPressureKpa.asStateFlow()

    private val _thresholds: MutableStateFlow<AlertThresholds> =
        MutableStateFlow(PressureTarget.thresholds(PressureTarget.DEFAULT_KPA))
    val thresholds: StateFlow<AlertThresholds> = _thresholds.asStateFlow()

    private val _dongleProtocolMode = MutableStateFlow(DongleProtocolMode.AUTO)
    val dongleProtocolMode = _dongleProtocolMode.asStateFlow()

    private val _staleFrameTimeoutMs = MutableStateFlow(ConnectionHealthPolicy.DEFAULT_STALE_FRAME_MS)
    val staleFrameTimeoutMs = _staleFrameTimeoutMs.asStateFlow()

    private val _silenceTimeoutMs = MutableStateFlow(ConnectionHealthPolicy.DEFAULT_SILENCE_MS)
    /** No bytes at all for this long means the dongle session is dead. */
    val silenceTimeoutMs = _silenceTimeoutMs.asStateFlow()

    private val _wheelMapping = MutableStateFlow<Map<String, String>>(emptyMap())
    val wheelMapping = _wheelMapping.asStateFlow()

    private val _pressureOffsets = MutableStateFlow<Map<String, Float>>(emptyMap())
    /** Sensor id → calibration offset in kPa ([PressureCalibration]); no entry = no correction. */
    val pressureOffsets = _pressureOffsets.asStateFlow()

    private val _showSpareWheel = MutableStateFlow(false)
    val showSpareWheel = _showSpareWheel.asStateFlow()

    private val _minLiveWheelPressureKpa = MutableStateFlow(SensorValidatorDefaults.MIN_LIVE_WHEEL_PRESSURE_KPA)
    val minLiveWheelPressureKpa = _minLiveWheelPressureKpa.asStateFlow()

    private val _teyesChecklist = MutableStateFlow(TeyesChecklist())
    val teyesChecklist = _teyesChecklist.asStateFlow()

    private val _headUnitStepsDone = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Keys of the ticked head unit steps ([HeadUnitStep]): the FYT ones from the old `teyes_*` flags,
     * the others from `head_unit_steps_done`.
     */
    val headUnitStepsDone: StateFlow<Set<String>> = _headUnitStepsDone.asStateFlow()

    private val _settingsUiMode = MutableStateFlow(SettingsUiMode.USER)
    val settingsUiMode = _settingsUiMode.asStateFlow()

    private val _onboardingComplete = MutableStateFlow(false)
    val onboardingComplete = _onboardingComplete.asStateFlow()

    private val _silentStartup = MutableStateFlow(false)
    val silentStartup = _silentStartup.asStateFlow()

    private val _floatingOverlayEnabled = MutableStateFlow(false)
    val floatingOverlayEnabled = _floatingOverlayEnabled.asStateFlow()

    private val _floatingOverlayPosition = MutableStateFlow(OverlayPosition.DEFAULT)
    val floatingOverlayPosition: StateFlow<OverlayPosition> = _floatingOverlayPosition.asStateFlow()

    private val _criticalAlertsFullscreen = MutableStateFlow(true)
    val criticalAlertsFullscreen = _criticalAlertsFullscreen.asStateFlow()

    /** After "Понятно", the red window and signal come back after this long. */
    private val _alertReminderMs = MutableStateFlow(AlertPresentation.DEFAULT_REMINDER_MS)
    val alertReminderMs = _alertReminderMs.asStateFlow()

    /** The stream of the alert signals; null = the device's default ([AlertSoundRoute.effective]). */
    private val _alertSoundRoute = MutableStateFlow<AlertSoundRoute?>(null)
    val alertSoundRoute = _alertSoundRoute.asStateFlow()

    private val _preferredUsbVidPid = MutableStateFlow<String?>(null)
    val preferredUsbVidPid = _preferredUsbVidPid.asStateFlow()

    private val _widgetThemeMode = MutableStateFlow(WidgetThemeMode.AUTO)
    val widgetThemeMode = _widgetThemeMode.asStateFlow()

    private val _diagnosticLogEnabled = MutableStateFlow(false)
    val diagnosticLogEnabled = _diagnosticLogEnabled.asStateFlow()

    private val _debugToolsEnabled = MutableStateFlow(false)
    val debugToolsEnabled = _debugToolsEnabled.asStateFlow()

    /** Experiment: acknowledge AA55 tyre frames ([com.tpms.app.data.usb.DongleSession.ackFrames]); applies from the next session. */
    private val _aa55AckFrames = MutableStateFlow(false)
    val aa55AckFrames = _aa55AckFrames.asStateFlow()

    init {
        scope.launch {
            context.settingsDataStore.data
                .retryWhen { cause, attempt ->
                    // An unreadable file must not stop the collector for good: retry with a growing
                    // pause (1 s doubling to 30 s) and apply the real values once readable.
                    if (cause !is IOException) return@retryWhen false
                    Log.w(TAG, "Settings unreadable, retrying: ${cause.message}")
                    loaded.value = true
                    delay((RETRY_MIN_MS shl attempt.coerceAtMost(5L).toInt()).coerceAtMost(RETRY_MAX_MS))
                    true
                }
                .collect { prefs ->
                    _pressureUnit.value = prefs[KEY_PRESSURE_UNIT]?.let { name ->
                        PressureUnit.entries.find { it.name == name }
                    } ?: PressureUnit.KPA

                    // Before the target existed only an absolute low limit was stored: derive the target from it.
                    val target = prefs[KEY_TARGET_PRESSURE] ?: PressureTarget.fromLegacyLow(prefs[KEY_LEGACY_LOW_PRESSURE])
                    _targetPressureKpa.value = target
                    _thresholds.value = PressureTarget.thresholds(
                        targetKpa = target,
                        highTempCelsius = SettingsLimits.highTempCelsius(prefs[KEY_HIGH_TEMP])
                    )

                    _dongleProtocolMode.value = prefs[KEY_DONGLE_PROTOCOL]?.let { name ->
                        DongleProtocolMode.entries.find { it.name == name }
                    } ?: DongleProtocolMode.AUTO

                    _staleFrameTimeoutMs.value = SettingsLimits.staleFrameTimeoutMs(prefs[KEY_STALE_FRAME_TIMEOUT_MS])
                    _silenceTimeoutMs.value = SettingsLimits.silenceTimeoutMs(prefs[KEY_SILENCE_TIMEOUT_MS])

                    val showSpare = prefs[KEY_SHOW_SPARE_WHEEL] ?: false
                    _showSpareWheel.value = showSpare

                    // SP mapping included while the spare is hidden: it still takes the sensor off its default slot.
                    _wheelMapping.value = WheelLayout.allSlots(showSpareWheel = true).associateWith { slot ->
                        prefs[wheelMappingKey(slot)] ?: ""
                    }

                    _pressureOffsets.value = PressureCalibration.decode(prefs[KEY_PRESSURE_OFFSETS])

                    _minLiveWheelPressureKpa.value = SettingsLimits.minLiveWheelPressureKpa(prefs[KEY_MIN_LIVE_WHEEL_PRESSURE])

                    _teyesChecklist.value = TeyesChecklist(
                        autoStart = prefs[KEY_TEYES_AUTO_START] ?: false,
                        batteryUnrestricted = prefs[KEY_TEYES_BATTERY] ?: false,
                        lockInRecents = prefs[KEY_TEYES_LOCK] ?: false,
                        bootCompleted = prefs[KEY_TEYES_BOOT] ?: false,
                        autoRunAwake = prefs[KEY_TEYES_AUTO_RUN_AWAKE] ?: false,
                        frontAppHome = prefs[KEY_TEYES_FRONTAPP_HOME] ?: false
                    )
                    _headUnitStepsDone.value = fytStepsDone(_teyesChecklist.value) +
                        (prefs[KEY_HEAD_UNIT_STEPS_DONE] ?: emptySet())

                    _settingsUiMode.value = SettingsUiMode.fromName(prefs[KEY_SETTINGS_UI_MODE])
                    _onboardingComplete.value = prefs[KEY_ONBOARDING_COMPLETE] ?: false
                    _silentStartup.value = prefs[KEY_SILENT_STARTUP] ?: false
                    _floatingOverlayEnabled.value = prefs[KEY_FLOATING_OVERLAY] ?: false
                    _floatingOverlayPosition.value = OverlayPosition.fromName(prefs[KEY_FLOATING_OVERLAY_POSITION])
                    _criticalAlertsFullscreen.value = prefs[KEY_CRITICAL_ALERTS_FULLSCREEN] ?: true
                    _alertReminderMs.value = reminderOrDefault(prefs[KEY_ALERT_REMINDER_MS])
                    _alertSoundRoute.value = AlertSoundRoute.fromName(prefs[KEY_ALERT_SOUND_ROUTE])
                    _preferredUsbVidPid.value = prefs[KEY_PREFERRED_USB_VID_PID]?.takeIf { it.isNotBlank() }
                    _widgetThemeMode.value = WidgetThemeMode.fromName(prefs[KEY_WIDGET_THEME_MODE])
                    _diagnosticLogEnabled.value = prefs[KEY_DIAGNOSTIC_LOG] ?: false
                    _debugToolsEnabled.value = prefs[KEY_DEBUG_TOOLS] ?: false
                    _aa55AckFrames.value = prefs[KEY_AA55_ACK_FRAMES] ?: false
                    loaded.value = true
                }
        }
    }

    /** Returns once the stored settings are applied (or, if the file is unreadable, with the defaults). */
    suspend fun awaitLoaded() {
        loaded.first { it }
    }

    suspend fun setPressureUnit(unit: PressureUnit) {
        context.settingsDataStore.edit { it[KEY_PRESSURE_UNIT] = unit.name }
    }

    suspend fun setTargetPressureKpa(kpa: Float) {
        context.settingsDataStore.edit { it[KEY_TARGET_PRESSURE] = PressureTarget.clamp(kpa) }
    }

    suspend fun setHighTempCelsius(celsius: Float) {
        context.settingsDataStore.edit { it[KEY_HIGH_TEMP] = SettingsLimits.highTempCelsius(celsius) }
    }

    suspend fun setDongleProtocolMode(mode: DongleProtocolMode) {
        context.settingsDataStore.edit { it[KEY_DONGLE_PROTOCOL] = mode.name }
    }

    suspend fun setStaleFrameTimeoutMs(timeoutMs: Long) {
        context.settingsDataStore.edit { it[KEY_STALE_FRAME_TIMEOUT_MS] = SettingsLimits.staleFrameTimeoutMs(timeoutMs) }
    }

    suspend fun setShowSpareWheel(enabled: Boolean) {
        context.settingsDataStore.edit { it[KEY_SHOW_SPARE_WHEEL] = enabled }
    }

    suspend fun setMinLiveWheelPressureKpa(value: Float) {
        context.settingsDataStore.edit { it[KEY_MIN_LIVE_WHEEL_PRESSURE] = SettingsLimits.minLiveWheelPressureKpa(value) }
    }

    suspend fun setWheelMapping(slot: String, sensorId: String) {
        context.settingsDataStore.edit { prefs ->
            prefs[wheelMappingKey(slot)] = sensorId
        }
    }

    /** Several slots in one write (a wheel swap must never be seen half done). */
    suspend fun setWheelMappings(entries: Map<String, String>) {
        context.settingsDataStore.edit { prefs ->
            entries.forEach { (slot, sensorId) -> prefs[wheelMappingKey(slot)] = sensorId }
        }
    }

    /** Sets one sensor's offset (clamped); 0 removes the correction. Read-modify-write in one edit. */
    suspend fun setPressureOffset(sensorId: String, offsetKpa: Float) {
        context.settingsDataStore.edit { prefs ->
            val offsets = PressureCalibration.decode(prefs[KEY_PRESSURE_OFFSETS]).toMutableMap()
            val clamped = PressureCalibration.clamp(offsetKpa)
            if (clamped == 0f) offsets.remove(sensorId) else offsets[sensorId] = clamped
            prefs[KEY_PRESSURE_OFFSETS] = PressureCalibration.encode(offsets)
        }
    }

    /** Ticks or unticks a head unit step: FYT steps in their old flags, the others in one set. */
    suspend fun setHeadUnitStep(step: HeadUnitStep, checked: Boolean) {
        if (step.fytFlag) {
            setTeyesChecklistItem(step.key, checked)
            return
        }
        context.settingsDataStore.edit { prefs ->
            val done = prefs[KEY_HEAD_UNIT_STEPS_DONE] ?: emptySet()
            prefs[KEY_HEAD_UNIT_STEPS_DONE] = if (checked) done + step.key else done - step.key
        }
    }

    private fun fytStepsDone(checklist: TeyesChecklist): Set<String> = buildSet {
        if (checklist.autoStart) add(HeadUnitStep.FYT_AUTO_START.key)
        if (checklist.autoRunAwake) add(HeadUnitStep.FYT_AUTO_RUN_AWAKE.key)
        if (checklist.batteryUnrestricted) add(HeadUnitStep.FYT_BATTERY.key)
        if (checklist.lockInRecents) add(HeadUnitStep.FYT_LOCK.key)
        if (checklist.bootCompleted) add(HeadUnitStep.FYT_BOOT.key)
    }

    suspend fun setTeyesChecklistItem(key: String, checked: Boolean) {
        val prefKey = when (key) {
            "auto_start" -> KEY_TEYES_AUTO_START
            "battery" -> KEY_TEYES_BATTERY
            "lock" -> KEY_TEYES_LOCK
            "boot" -> KEY_TEYES_BOOT
            "auto_run_awake" -> KEY_TEYES_AUTO_RUN_AWAKE
            "frontapp_home" -> KEY_TEYES_FRONTAPP_HOME
            else -> return
        }
        context.settingsDataStore.edit { it[prefKey] = checked }
    }

    suspend fun setSettingsUiMode(mode: SettingsUiMode) {
        context.settingsDataStore.edit { it[KEY_SETTINGS_UI_MODE] = mode.name }
    }

    suspend fun setOnboardingComplete(complete: Boolean) {
        context.settingsDataStore.edit { it[KEY_ONBOARDING_COMPLETE] = complete }
    }

    suspend fun setSilentStartup(enabled: Boolean) {
        context.settingsDataStore.edit { it[KEY_SILENT_STARTUP] = enabled }
    }

    suspend fun setFloatingOverlayEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[KEY_FLOATING_OVERLAY] = enabled }
    }

    suspend fun setFloatingOverlayPosition(position: OverlayPosition) {
        context.settingsDataStore.edit { it[KEY_FLOATING_OVERLAY_POSITION] = position.name }
    }

    suspend fun setCriticalAlertsFullscreen(enabled: Boolean) {
        context.settingsDataStore.edit { it[KEY_CRITICAL_ALERTS_FULLSCREEN] = enabled }
    }

    suspend fun setAlertReminderMs(ms: Long) {
        context.settingsDataStore.edit { it[KEY_ALERT_REMINDER_MS] = reminderOrDefault(ms) }
    }

    suspend fun setAlertSoundRoute(route: AlertSoundRoute) {
        context.settingsDataStore.edit { it[KEY_ALERT_SOUND_ROUTE] = route.name }
    }

    /** Only the offered intervals are stored; anything else falls back to the default. */
    private fun reminderOrDefault(ms: Long?): Long =
        ms?.takeIf { it in AlertPresentation.REMINDER_CHOICES_MS } ?: AlertPresentation.DEFAULT_REMINDER_MS

    suspend fun setPreferredUsbVidPid(vidPid: String?) {
        context.settingsDataStore.edit {
            if (vidPid.isNullOrBlank()) {
                it.remove(KEY_PREFERRED_USB_VID_PID)
            } else {
                it[KEY_PREFERRED_USB_VID_PID] = vidPid
            }
        }
    }

    suspend fun setWidgetThemeMode(mode: WidgetThemeMode) {
        context.settingsDataStore.edit { it[KEY_WIDGET_THEME_MODE] = mode.name }
    }

    suspend fun setDiagnosticLogEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[KEY_DIAGNOSTIC_LOG] = enabled }
    }

    suspend fun setDebugToolsEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[KEY_DEBUG_TOOLS] = enabled }
    }

    suspend fun setAa55AckFrames(enabled: Boolean) {
        context.settingsDataStore.edit { it[KEY_AA55_ACK_FRAMES] = enabled }
    }

    suspend fun applyImported(imported: ImportedSettings) {
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_PRESSURE_UNIT] = imported.pressureUnit.name
            prefs[KEY_TARGET_PRESSURE] = PressureTarget.clamp(imported.targetPressureKpa)
            prefs[KEY_HIGH_TEMP] = SettingsLimits.highTempCelsius(imported.highTempCelsius)
            prefs[KEY_DONGLE_PROTOCOL] = imported.dongleProtocolMode.name
            prefs[KEY_STALE_FRAME_TIMEOUT_MS] = SettingsLimits.staleFrameTimeoutMs(imported.staleFrameTimeoutMs)
            prefs[KEY_SHOW_SPARE_WHEEL] = imported.showSpareWheel
            prefs[KEY_MIN_LIVE_WHEEL_PRESSURE] = SettingsLimits.minLiveWheelPressureKpa(imported.minLiveWheelPressureKpa)
            prefs[KEY_TEYES_AUTO_START] = imported.teyesChecklist.autoStart
            prefs[KEY_TEYES_BATTERY] = imported.teyesChecklist.batteryUnrestricted
            prefs[KEY_TEYES_LOCK] = imported.teyesChecklist.lockInRecents
            prefs[KEY_TEYES_BOOT] = imported.teyesChecklist.bootCompleted
            prefs[KEY_TEYES_AUTO_RUN_AWAKE] = imported.teyesChecklist.autoRunAwake
            prefs[KEY_TEYES_FRONTAPP_HOME] = imported.teyesChecklist.frontAppHome
            prefs[KEY_ONBOARDING_COMPLETE] = imported.onboardingComplete
            prefs[KEY_SILENT_STARTUP] = imported.silentStartup
            prefs[KEY_FLOATING_OVERLAY] = imported.floatingOverlayEnabled
            prefs[KEY_CRITICAL_ALERTS_FULLSCREEN] = imported.criticalAlertsFullscreen
            prefs[KEY_ALERT_REMINDER_MS] = reminderOrDefault(imported.alertReminderMs)
            imported.alertSoundRoute?.let { prefs[KEY_ALERT_SOUND_ROUTE] = it.name }
                ?: prefs.remove(KEY_ALERT_SOUND_ROUTE)
            imported.preferredUsbVidPid?.let { prefs[KEY_PREFERRED_USB_VID_PID] = it }
                ?: prefs.remove(KEY_PREFERRED_USB_VID_PID)
            prefs[KEY_WIDGET_THEME_MODE] = imported.widgetThemeMode.name
            prefs[KEY_DIAGNOSTIC_LOG] = imported.diagnosticLogEnabled
            prefs[KEY_DEBUG_TOOLS] = imported.debugToolsEnabled
            prefs[KEY_PRESSURE_OFFSETS] = PressureCalibration.encode(imported.pressureOffsets)
            // All five slots: the SP mapping counts even with the spare hidden.
            WheelLayout.allSlots(showSpareWheel = true).forEach { slot ->
                prefs[wheelMappingKey(slot)] = imported.wheelMapping[slot].orEmpty()
            }
        }
    }

    companion object {
        private const val TAG = "SettingsStore"
        private const val RETRY_MIN_MS = 1_000L
        private const val RETRY_MAX_MS = 30_000L

        private val KEY_SETTINGS_UI_MODE = stringPreferencesKey("settings_ui_mode")

        private val KEY_PRESSURE_UNIT = stringPreferencesKey("pressure_unit")
        private val KEY_TARGET_PRESSURE = floatPreferencesKey("target_pressure_kpa")
        /** Read once for the migration to [KEY_TARGET_PRESSURE]; never written any more. */
        private val KEY_LEGACY_LOW_PRESSURE = floatPreferencesKey("low_pressure_kpa")
        private val KEY_HIGH_TEMP = floatPreferencesKey("high_temp_celsius")
        private val KEY_DONGLE_PROTOCOL = stringPreferencesKey("dongle_protocol")
        private val KEY_STALE_FRAME_TIMEOUT_MS = longPreferencesKey("stale_frame_timeout_ms")
        private val KEY_SILENCE_TIMEOUT_MS = longPreferencesKey("silence_timeout_ms")
        private val KEY_PRESSURE_OFFSETS = stringPreferencesKey("sensor_pressure_offsets")
        private val KEY_SHOW_SPARE_WHEEL = booleanPreferencesKey("show_spare_wheel")
        private val KEY_MIN_LIVE_WHEEL_PRESSURE = floatPreferencesKey("min_live_wheel_pressure_kpa")
        private val KEY_TEYES_AUTO_START = booleanPreferencesKey("teyes_auto_start")
        private val KEY_TEYES_BATTERY = booleanPreferencesKey("teyes_battery")
        private val KEY_TEYES_LOCK = booleanPreferencesKey("teyes_lock")
        private val KEY_TEYES_BOOT = booleanPreferencesKey("teyes_boot")
        private val KEY_TEYES_AUTO_RUN_AWAKE = booleanPreferencesKey("teyes_auto_run_awake")
        private val KEY_TEYES_FRONTAPP_HOME = booleanPreferencesKey("teyes_frontapp_home")
        private val KEY_HEAD_UNIT_STEPS_DONE = stringSetPreferencesKey("head_unit_steps_done")
        private val KEY_ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")
        private val KEY_SILENT_STARTUP = booleanPreferencesKey("silent_startup")
        private val KEY_FLOATING_OVERLAY = booleanPreferencesKey("floating_overlay")
        private val KEY_FLOATING_OVERLAY_POSITION = stringPreferencesKey("floating_overlay_position")
        private val KEY_CRITICAL_ALERTS_FULLSCREEN = booleanPreferencesKey("critical_alerts_fullscreen")
        private val KEY_ALERT_REMINDER_MS = longPreferencesKey("alert_reminder_ms")
        private val KEY_ALERT_SOUND_ROUTE = stringPreferencesKey("alert_sound_route")
        private val KEY_PREFERRED_USB_VID_PID = stringPreferencesKey("preferred_usb_vid_pid")
        private val KEY_WIDGET_THEME_MODE = stringPreferencesKey("widget_theme_mode")
        private val KEY_DIAGNOSTIC_LOG = booleanPreferencesKey("diagnostic_log_enabled")
        private val KEY_DEBUG_TOOLS = booleanPreferencesKey("debug_tools_enabled")
        private val KEY_AA55_ACK_FRAMES = booleanPreferencesKey("aa55_ack_frames")

        private fun wheelMappingKey(slot: String) = stringPreferencesKey("wheel_map_$slot")
    }
}
