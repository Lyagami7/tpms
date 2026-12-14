package com.tpms.app.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.tpms.app.R
import com.tpms.app.domain.PressureCalibration
import com.tpms.app.domain.WheelLayout
import com.tpms.app.domain.model.PressureUnit
import com.tpms.app.domain.model.TireSensor
import com.tpms.app.ui.localizedLabel
import com.tpms.app.ui.localizedPressure
import com.tpms.app.ui.wheelPositionLabel

/**
 * Which sensor sits on which wheel. On top, the car with double arrows: one tap swaps two wheels'
 * sensors, as after a tyre rotation ([WheelSwapDiagram]). Below, per wheel its live pressure, with the
 * sensor id and whether the receiver placed it or the user did in small print; a tap picks "detect automatically" or a sensor from a list showing live pressures,
 * so the user can find it by letting air out of one tyre. The rarely needed reading correction is
 * a separate screen ([SensorCorrectionScreen]).
 */
@Composable
fun SensorsScreen(
    onBack: () -> Unit,
    onOpenCorrection: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val pressureUnit by viewModel.pressureUnit.collectAsState()
    val wheelMapping by viewModel.wheelMapping.collectAsState()
    val mappableSensors by viewModel.mappableSensors.collectAsState()
    val wheelAssignment by viewModel.wheelAssignment.collectAsState()
    val showSpareWheel by viewModel.showSpareWheel.collectAsState()
    val message by viewModel.message.collectAsState()

    SettingsPage(
        title = stringResource(R.string.settings_sensors),
        onBack = onBack,
        message = message,
        onMessageShown = viewModel::clearMessage
    ) {
        settingsSection(title = null, footer = R.string.settings_wheels_swap_hint) {
            WheelSwapDiagram(
                wheels = wheelAssignment,
                unit = pressureUnit,
                onSwap = viewModel::swapWheels
            )
        }
        settingsSection(
            title = R.string.settings_sensor_mapping_title,
            footer = R.string.settings_sensors_footer
        ) {
            if (mappableSensors.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_no_sensors),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                )
                SettingsGroupDivider()
            }
            WheelLayout.allSlots(showSpareWheel).forEachIndexed { index, slot ->
                if (index > 0) SettingsGroupDivider()
                WheelMappingRow(
                    slot = slot,
                    mappedId = wheelMapping[slot].orEmpty(),
                    placed = wheelAssignment[slot],
                    sensors = mappableSensors,
                    unit = pressureUnit,
                    onSelect = { viewModel.setWheelMapping(slot, it) }
                )
            }
            SettingsGroupDivider()
            SettingsSwitchRow(
                label = stringResource(R.string.settings_show_spare_wheel),
                checked = showSpareWheel,
                onCheckedChange = viewModel::setShowSpareWheel
            )
        }
        settingsSection(title = null) {
            SettingsNavigationRow(
                label = stringResource(R.string.settings_sensor_calibration),
                description = stringResource(R.string.settings_sensor_correction_hint),
                onClick = onOpenCorrection
            )
        }
    }
}

/**
 * Per-sensor reading correction against an accurate gauge: one stepper per placed wheel with what the
 * sensor reports and what will be shown. The offset belongs to the sensor and moves with it.
 */
@Composable
fun SensorCorrectionScreen(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val pressureUnit by viewModel.pressureUnit.collectAsState()
    val wheelAssignment by viewModel.wheelAssignment.collectAsState()
    val showSpareWheel by viewModel.showSpareWheel.collectAsState()
    val pressureOffsets by viewModel.pressureOffsets.collectAsState()

    SettingsPage(title = stringResource(R.string.settings_sensor_calibration), onBack = onBack) {
        val calibratable = WheelLayout.allSlots(showSpareWheel).mapNotNull { slot ->
            wheelAssignment[slot]?.let { slot to it }
        }
        settingsSection(title = null, footer = R.string.settings_sensor_calibration_footer) {
            if (calibratable.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_no_sensors),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                )
            }
            calibratable.forEachIndexed { index, (slot, sensor) ->
                if (index > 0) SettingsGroupDivider()
                PressureOffsetRow(
                    slot = slot,
                    sensor = sensor,
                    offsetKpa = pressureOffsets[sensor.id] ?: 0f,
                    unit = pressureUnit,
                    onStep = { up -> viewModel.stepPressureOffset(sensor.id, up) }
                )
            }
        }
    }
}

/**
 * One wheel's calibration: the offset with − / +, and what the sensor reports next to the corrected
 * value with the offset as set now (the shown pressures elsewhere follow from the next reading).
 */
@Composable
private fun PressureOffsetRow(
    slot: String,
    sensor: TireSensor,
    offsetKpa: Float,
    unit: PressureUnit,
    onStep: (up: Boolean) -> Unit
) {
    val raw = sensor.rawPressureKpa
    val description = if (raw.isFinite()) {
        stringResource(
            R.string.settings_sensor_calibration_preview,
            PressureCalibration.format(raw, unit),
            PressureCalibration.format(raw + offsetKpa, unit),
            unit.localizedLabel()
        )
    } else {
        null
    }
    SettingsStepperRow(
        label = wheelPositionLabel(slot),
        description = description,
        value = "${PressureCalibration.formatOffset(offsetKpa, unit)} ${unit.localizedLabel()}",
        onDecrease = { onStep(false) },
        onIncrease = { onStep(true) }
    )
}

@Composable
private fun WheelMappingRow(
    slot: String,
    mappedId: String,
    placed: TireSensor?,
    sensors: Map<String, TireSensor>,
    unit: PressureUnit,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    // The wheel and its pressure first; which sensor (and why) small underneath.
    val shown = if (mappedId.isBlank()) placed else sensors[mappedId]
    val value = shown?.let { sensorSummary(it, unit) } ?: stringResource(R.string.settings_sensor_none)
    val description = when {
        mappedId.isNotBlank() -> stringResource(R.string.settings_sensor_manual_desc, mappedId)
        placed != null -> stringResource(R.string.settings_sensor_auto_desc, placed.id)
        else -> stringResource(R.string.settings_sensor_auto_empty)
    }

    Box {
        SettingsNavigationRow(
            label = wheelPositionLabel(slot),
            description = description,
            value = value,
            onClick = { expanded = true }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.settings_sensor_auto_option)) },
                onClick = {
                    expanded = false
                    onSelect("")
                }
            )
            sensors.values.forEach { sensor ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.settings_sensor_option, sensorSummary(sensor, unit), sensor.id)) },
                    onClick = {
                        expanded = false
                        onSelect(sensor.id)
                    }
                )
            }
        }
    }
}

@Composable
private fun sensorSummary(sensor: TireSensor, unit: PressureUnit): String {
    val pressure = if (sensor.pressureKpa.isFinite()) {
        unit.localizedPressure(sensor.pressureKpa)
    } else {
        stringResource(R.string.value_em_dash)
    }
    return if (sensor.temperatureCelsius.isFinite()) {
        "$pressure · %.0f°C".format(sensor.temperatureCelsius)
    } else {
        pressure
    }
}
