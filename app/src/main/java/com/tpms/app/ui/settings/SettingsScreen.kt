package com.tpms.app.ui.settings

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.tpms.app.R
import com.tpms.app.data.settings.AppLanguage
import com.tpms.app.domain.AlertPresentation
import com.tpms.app.domain.AlertSoundRoute
import com.tpms.app.domain.PressureTarget
import com.tpms.app.domain.WheelLayout
import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.OverlayPosition
import com.tpms.app.domain.model.PressureUnit
import com.tpms.app.domain.model.WidgetThemeMode
import com.tpms.app.startup.SetupStatus
import com.tpms.app.ui.localizedLabel
import com.tpms.app.ui.localizedPressure

/**
 * What a driver may want to change, in plain words: the recommended pressure (with the limits it gives
 * spelled out), sensors, the alert signal and display. Picking the sound stream lives behind "Can't hear
 * the signal?", head unit permissions in the system check, engineering knobs in the hidden service menu.
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenSensors: () -> Unit,
    onOpenSystemCheck: () -> Unit,
    onOpenAlertSound: () -> Unit,
    onOpenServiceMenu: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val pressureUnit by viewModel.pressureUnit.collectAsState()
    val targetKpa by viewModel.targetPressureKpa.collectAsState()
    val wheelAssignment by viewModel.wheelAssignment.collectAsState()
    val criticalAlertsFullscreen by viewModel.criticalAlertsFullscreen.collectAsState()
    val alertReminderMs by viewModel.alertReminderMs.collectAsState()
    val alertSoundRoute by viewModel.alertSoundRoute.collectAsState()
    val floatingOverlayEnabled by viewModel.floatingOverlayEnabled.collectAsState()
    val floatingOverlayPosition by viewModel.floatingOverlayPosition.collectAsState()
    val themeMode by viewModel.themeMode.collectAsState()
    val language by viewModel.language.collectAsState()
    val context = LocalContext.current
    val setupStatus by viewModel.setupStatus.collectAsState()
    val serviceMenuUnlocked by viewModel.serviceMenuUnlocked.collectAsState()
    val message by viewModel.message.collectAsState()
    val calibrationProposal by viewModel.calibrationProposalKpa.collectAsState()

    RefreshSetupStatusOnResume(viewModel)

    calibrationProposal?.let { proposed ->
        AlertDialog(
            onDismissRequest = viewModel::dismissCalibration,
            title = {
                Text(stringResource(R.string.settings_calibrate_confirm_title, pressureUnit.localizedPressure(proposed)))
            },
            text = { Text(stringResource(R.string.settings_calibrate_confirm_text)) },
            confirmButton = {
                TextButton(onClick = viewModel::confirmCalibration) {
                    Text(stringResource(R.string.settings_calibrate_confirm_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissCalibration) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }

    val problems = setupStatus.problemCount()

    SettingsPage(
        title = stringResource(R.string.title_settings),
        onBack = onBack,
        message = message,
        onMessageShown = viewModel::clearMessage
    ) {
        // Something to fix comes first; otherwise the check sits quietly near the end.
        if (problems > 0) systemSection(problems, onOpenSystemCheck)

        settingsSection(
            title = R.string.settings_section_tyres,
            footerText = { targetLimitsText(targetKpa, pressureUnit) }
        ) {
            SettingsStepperRow(
                label = stringResource(R.string.settings_target_pressure),
                description = stringResource(R.string.settings_target_pressure_hint),
                value = pressureUnit.localizedPressure(targetKpa),
                onDecrease = { viewModel.stepTargetPressure(up = false) },
                onIncrease = { viewModel.stepTargetPressure(up = true) }
            )
            SettingsGroupDivider()
            SettingsActionRow(
                label = stringResource(R.string.settings_calibrate),
                description = stringResource(R.string.settings_calibrate_hint),
                onClick = viewModel::acceptCurrentPressures
            )
            SettingsGroupDivider()
            SettingsSegmentedRow(
                label = stringResource(R.string.settings_pressure_unit),
                options = listOf(PressureUnit.BAR, PressureUnit.PSI, PressureUnit.KPA),
                selected = pressureUnit,
                optionLabel = { it.localizedLabel() },
                onSelect = viewModel::setPressureUnit
            )
        }

        settingsSection(title = null) {
            val placed = WheelLayout.ORDER.count { it in wheelAssignment }
            SettingsNavigationRow(
                label = stringResource(R.string.settings_sensors_row),
                description = stringResource(R.string.settings_sensors_row_hint),
                value = stringResource(R.string.settings_sensors_value, placed, WheelLayout.ORDER.size),
                onClick = onOpenSensors
            )
        }

        settingsSection(title = R.string.settings_section_alerts) {
            val testFailed = stringResource(R.string.settings_alert_test_failed)
            SettingsNavigationRow(
                label = stringResource(R.string.settings_alert_test_fault),
                description = stringResource(R.string.settings_alert_test_fault_hint),
                onClick = {
                    if (!viewModel.postTestAlert(AlertLevel.FAULT)) {
                        Toast.makeText(context, testFailed, Toast.LENGTH_LONG).show()
                    }
                }
            )
            SettingsGroupDivider()
            SettingsNavigationRow(
                label = stringResource(R.string.settings_alert_test_attention),
                description = stringResource(R.string.settings_alert_test_attention_hint),
                onClick = {
                    if (!viewModel.postTestAlert(AlertLevel.ATTENTION)) {
                        Toast.makeText(context, testFailed, Toast.LENGTH_LONG).show()
                    }
                }
            )
            SettingsGroupDivider()
            SettingsNavigationRow(
                label = stringResource(R.string.settings_alert_sound_help),
                description = stringResource(
                    R.string.settings_alert_sound_help_hint,
                    stringResource(alertSoundRouteLabel(alertSoundRoute))
                ),
                onClick = onOpenAlertSound
            )
            SettingsGroupDivider()
            SettingsChoiceRow(
                label = stringResource(R.string.settings_alert_reminder),
                description = stringResource(R.string.settings_alert_reminder_hint),
                options = AlertPresentation.REMINDER_CHOICES_MS,
                selected = alertReminderMs,
                optionLabel = {
                    val minutes = (it / 60_000L).toInt()
                    pluralStringResource(R.plurals.settings_alert_reminder_after, minutes, minutes)
                },
                onSelect = viewModel::setAlertReminderMs
            )
            SettingsGroupDivider()
            SettingsSwitchRow(
                label = stringResource(R.string.settings_critical_alerts_fullscreen),
                description = stringResource(R.string.settings_critical_alerts_fullscreen_hint),
                checked = criticalAlertsFullscreen,
                onCheckedChange = viewModel::setCriticalAlertsFullscreen
            )
        }

        settingsSection(title = R.string.settings_section_display) {
            SettingsSegmentedRow(
                label = stringResource(R.string.settings_appearance),
                options = listOf(WidgetThemeMode.AUTO, WidgetThemeMode.DARK, WidgetThemeMode.LIGHT),
                selected = themeMode,
                optionLabel = { it.appearanceLabel() },
                onSelect = viewModel::setThemeMode
            )
            SettingsGroupDivider()
            // Fifteen choices: a list in a dialog, not side-by-side buttons.
            SettingsChoiceRow(
                label = stringResource(R.string.settings_language),
                options = AppLanguage.entries,
                selected = language,
                optionLabel = { it.label() },
                onSelect = { viewModel.setLanguage(it, context) }
            )
            SettingsGroupDivider()
            SettingsNavigationRow(
                label = stringResource(R.string.settings_widget_add_simple),
                description = stringResource(R.string.settings_section_widget_hint_simple),
                onClick = { viewModel.pinWidgetToHome() }
            )
            SettingsGroupDivider()
            SettingsSwitchRow(
                label = stringResource(R.string.settings_floating_overlay),
                description = stringResource(R.string.settings_floating_overlay_hint),
                checked = floatingOverlayEnabled,
                onCheckedChange = viewModel::setFloatingOverlayEnabled
            )
            if (floatingOverlayEnabled) {
                SettingsGroupDivider()
                SettingsChoiceRow(
                    label = stringResource(R.string.settings_floating_overlay_position),
                    description = stringResource(R.string.settings_floating_overlay_position_hint),
                    options = OverlayPosition.entries,
                    selected = floatingOverlayPosition,
                    optionLabel = { stringResource(it.labelRes()) },
                    onSelect = viewModel::setFloatingOverlayPosition
                )
            }
        }

        if (problems == 0) systemSection(problems, onOpenSystemCheck)

        settingsSection(
            title = R.string.settings_section_about,
            footer = R.string.settings_about_credits
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = viewModel::onVersionTapped)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.settings_version),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = viewModel.versionName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (serviceMenuUnlocked) {
                SettingsGroupDivider()
                SettingsNavigationRow(
                    label = stringResource(R.string.settings_service_menu),
                    onClick = onOpenServiceMenu
                )
            }
        }
    }
}

private fun LazyListScope.systemSection(problems: Int, onOpenSystemCheck: () -> Unit) {
    settingsSection(title = null) {
        SettingsStatusRow(
            label = stringResource(R.string.settings_system_check),
            description = if (problems == 0) {
                stringResource(R.string.settings_system_ok)
            } else {
                pluralStringResource(R.plurals.settings_system_problems, problems, problems)
            },
            ok = problems == 0,
            onClick = onOpenSystemCheck
        )
    }
}

/** The limits the recommended pressure gives, in the user's unit: no percentages to work out. */
@Composable
private fun targetLimitsText(targetKpa: Float, unit: PressureUnit): String {
    val limits = PressureTarget.thresholds(targetKpa)
    return stringResource(
        R.string.settings_target_limits,
        unit.localizedPressure(limits.lowPressureKpa),
        unit.localizedPressure(limits.highPressureKpa),
        unit.localizedPressure(limits.criticalLowPressureKpa)
    )
}

/** What the system check flags; the main settings page shows the count. */
fun SetupStatus.problemCount(): Int = listOf(
    !serviceRunning,
    !batteryUnrestricted,
    !notificationsEnabled,
    headUnitSteps && !checklistComplete
).count { it }

@Composable
private fun WidgetThemeMode.appearanceLabel(): String = when (this) {
    WidgetThemeMode.AUTO -> stringResource(R.string.settings_appearance_auto)
    WidgetThemeMode.DARK -> stringResource(R.string.settings_appearance_dark)
    WidgetThemeMode.LIGHT -> stringResource(R.string.settings_appearance_light)
}

/** Each language by its own name, so it can be found whatever the current one. */
@Composable
private fun AppLanguage.label(): String =
    if (this == AppLanguage.SYSTEM) stringResource(R.string.settings_language_system) else nativeName

/** Permissions can change in system settings while we are away: re-read them on every resume. */
@Composable
fun RefreshSetupStatusOnResume(viewModel: SettingsViewModel) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshRuntimeSetupStatus()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

@StringRes
private fun OverlayPosition.labelRes(): Int = when (this) {
    OverlayPosition.TOP_CENTER -> R.string.overlay_position_top_center
    OverlayPosition.TOP_LEFT -> R.string.overlay_position_top_left
    OverlayPosition.TOP_RIGHT -> R.string.overlay_position_top_right
    OverlayPosition.BOTTOM_LEFT -> R.string.overlay_position_bottom_left
    OverlayPosition.BOTTOM_RIGHT -> R.string.overlay_position_bottom_right
}

@StringRes
internal fun alertSoundRouteLabel(route: AlertSoundRoute): Int = when (route) {
    AlertSoundRoute.ALARM -> R.string.settings_alert_sound_route_alarm
    AlertSoundRoute.NAVIGATION -> R.string.settings_alert_sound_route_navigation
    AlertSoundRoute.MEDIA -> R.string.settings_alert_sound_route_media
}
