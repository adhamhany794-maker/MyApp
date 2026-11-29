package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.automation.RoutineGeofenceMapper
import com.example.models.AppLanguage
import com.example.models.GeofenceTriggerMode
import com.example.models.SimulatedLocation
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.utils.AppStrings
import com.example.utils.stringsFor
import java.util.Locale
import kotlin.math.roundToInt

private val presetPlaceCoordinates: Map<SimulatedLocation, Pair<Double, Double>> = mapOf(
    SimulatedLocation.HOME to (24.7136 to 46.6753),
    SimulatedLocation.UNIVERSITY to (24.7254 to 46.6204),
    SimulatedLocation.WORKPLACE to (24.6912 to 46.6852),
    SimulatedLocation.LIBRARY to (24.7021 to 46.6615),
    SimulatedLocation.CUSTOM to (24.7136 to 46.6753)
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocationPlaceSectionCard(
    strings: AppStrings,
    geofenceTriggerMode: GeofenceTriggerMode,
    onGeofenceTriggerModeChange: (GeofenceTriggerMode) -> Unit,
    placeName: String,
    onPlaceNameChange: (String) -> Unit,
    latitude: Double?,
    longitude: Double?,
    radiusMeters: Float,
    onRadiusMetersChange: (Float) -> Unit,
    selectedPresetLocation: SimulatedLocation,
    onSelectPresetPlace: (SimulatedLocation, Double, Double, String) -> Unit,
    onPickOnMapClick: () -> Unit,
    onUseCurrentLocationClick: () -> Unit,
    isFetchingCurrentLocation: Boolean,
    locationErrorText: String? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = strings.locationPlaceSectionTitle,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )

        Text(
            text = strings.locationTriggerWhenLabel,
            style = MaterialTheme.typography.labelLarge
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                GeofenceTriggerMode.ON_ARRIVE to strings.locationModeArrive,
                GeofenceTriggerMode.ON_LEAVE to strings.locationModeLeave,
                GeofenceTriggerMode.BOTH to strings.locationModeBoth
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = geofenceTriggerMode == mode,
                    onClick = { onGeofenceTriggerModeChange(mode) },
                    label = { Text(label) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("geofence_mode_${mode.name}")
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = onPickOnMapClick,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("pick_on_map_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Map,
                    contentDescription = strings.pickOnMapBtn,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(strings.pickOnMapBtn, maxLines = 1)
            }

            OutlinedButton(
                onClick = onUseCurrentLocationClick,
                enabled = !isFetchingCurrentLocation,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("use_current_location_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.MyLocation,
                    contentDescription = strings.useCurrentLocationBtn,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (isFetchingCurrentLocation) strings.locationFetchingCurrentMsg
                    else strings.useCurrentLocationBtn,
                    maxLines = 1
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                SimulatedLocation.HOME,
                SimulatedLocation.UNIVERSITY,
                SimulatedLocation.WORKPLACE,
                SimulatedLocation.LIBRARY
            ).forEach { preset ->
                val coords = presetPlaceCoordinates[preset] ?: (24.7136 to 46.6753)
                val presetLabel = strings.locationLabel(preset)
                FilterChip(
                    selected = selectedPresetLocation == preset && placeName == presetLabel,
                    onClick = {
                        onSelectPresetPlace(preset, coords.first, coords.second, presetLabel)
                    },
                    label = { Text(presetLabel) },
                    modifier = Modifier.testTag("preset_place_${preset.name}")
                )
            }
        }

        OutlinedTextField(
            value = placeName,
            onValueChange = onPlaceNameChange,
            label = { Text(strings.locationPlaceNameLabel) },
            placeholder = { Text(strings.locationPlaceNameHint) },
            singleLine = true,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("location_place_name_input")
        )

        if (latitude != null && longitude != null) {
            Surface(
                color = StatusEmerald.copy(alpha = 0.12f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("attached_place_summary")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocationOn,
                        contentDescription = null,
                        tint = StatusEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${strings.locationSelectedCoordsLabel}: ${placeName.ifBlank { strings.locationLabel(selectedPresetLocation) }}",
                            style = MaterialTheme.typography.labelLarge,
                            color = StatusEmerald
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "%.5f, %.5f • %dm",
                                latitude,
                                longitude,
                                radiusMeters.roundToInt()
                            ),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("no_place_attached_hint")
            ) {
                Text(
                    text = strings.locationNoPlaceSelectedHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                )
            }
        }

        if (locationErrorText != null) {
            Text(
                text = locationErrorText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("location_place_error")
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = strings.locationRadiusLabel,
                style = MaterialTheme.typography.labelLarge
            )
            Text(
                text = "${radiusMeters.roundToInt()}m",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold
                ),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("radius_value_text")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalIconButton(
                onClick = {
                    onRadiusMetersChange(
                        (radiusMeters - 50f).coerceIn(
                            RoutineGeofenceMapper.MIN_RADIUS_METERS,
                            RoutineGeofenceMapper.MAX_RADIUS_METERS
                        )
                    )
                },
                modifier = Modifier
                    .size(48.dp)
                    .testTag("radius_minus_btn")
            ) {
                Icon(Icons.Rounded.Remove, contentDescription = "Decrease radius")
            }

            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(100, 150, 300, 500).forEach { r ->
                    FilterChip(
                        selected = radiusMeters.roundToInt() == r,
                        onClick = { onRadiusMetersChange(r.toFloat()) },
                        label = { Text("${r}m") },
                        modifier = Modifier.testTag("radius_chip_$r")
                    )
                }
            }

            FilledTonalIconButton(
                onClick = {
                    onRadiusMetersChange(
                        (radiusMeters + 50f).coerceIn(
                            RoutineGeofenceMapper.MIN_RADIUS_METERS,
                            RoutineGeofenceMapper.MAX_RADIUS_METERS
                        )
                    )
                },
                modifier = Modifier
                    .size(48.dp)
                    .testTag("radius_plus_btn")
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Increase radius")
            }
        }

        Text(
            text = strings.locationFallbackTimeHint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun MapPlacePickerDialog(
    strings: AppStrings,
    initialLatitude: Double,
    initialLongitude: Double,
    initialPlaceName: String,
    radiusMeters: Float,
    onRequestCurrentLocation: ((Double, Double) -> Unit) -> Unit,
    onConfirm: (latitude: Double, longitude: Double, placeName: String) -> Unit,
    onDismiss: () -> Unit
) {
    var centerLat by remember { mutableStateOf(initialLatitude) }
    var centerLng by remember { mutableStateOf(initialLongitude) }
    var zoomSpanDeg by remember { mutableFloatStateOf(0.02f) }
    var pinNormX by remember { mutableFloatStateOf(0.5f) }
    var pinNormY by remember { mutableFloatStateOf(0.5f) }
    var nameInput by remember { mutableStateOf(initialPlaceName) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val selectedLat = centerLat + (0.5f - pinNormY) * zoomSpanDeg
    val selectedLng = centerLng + (pinNormX - 0.5f) * zoomSpanDeg

    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.tertiary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val bgColor = MaterialTheme.colorScheme.surfaceVariant

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag("map_place_picker_dialog")
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = strings.locationMapPickerTitle,
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = strings.locationMapPickerSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(250.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(bgColor)
                        .onSizeChanged { canvasSize = it }
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                if (canvasSize.width > 0 && canvasSize.height > 0) {
                                    pinNormX = (offset.x / canvasSize.width.toFloat()).coerceIn(0.05f, 0.95f)
                                    pinNormY = (offset.y / canvasSize.height.toFloat()).coerceIn(0.05f, 0.95f)
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures { change, _ ->
                                change.consume()
                                if (canvasSize.width > 0 && canvasSize.height > 0) {
                                    pinNormX = (change.position.x / canvasSize.width.toFloat()).coerceIn(0.05f, 0.95f)
                                    pinNormY = (change.position.y / canvasSize.height.toFloat()).coerceIn(0.05f, 0.95f)
                                }
                            }
                        }
                        .testTag("interactive_map_canvas")
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val w = size.width
                        val h = size.height

                        // Stylized urban blocks & roads
                        drawRect(color = bgColor)
                        val blockColor = Color(0x22689F38)
                        drawRoundRect(
                            color = blockColor,
                            topLeft = Offset(w * 0.08f, h * 0.12f),
                            size = Size(w * 0.24f, h * 0.22f),
                            cornerRadius = CornerRadius(14f, 14f)
                        )
                        drawRoundRect(
                            color = Color(0x1E0288D1),
                            topLeft = Offset(w * 0.64f, h * 0.56f),
                            size = Size(w * 0.28f, h * 0.3f),
                            cornerRadius = CornerRadius(18f, 18f)
                        )
                        drawRoundRect(
                            color = blockColor,
                            topLeft = Offset(w * 0.62f, h * 0.10f),
                            size = Size(w * 0.28f, h * 0.25f),
                            cornerRadius = CornerRadius(12f, 12f)
                        )

                        // Street grid lines
                        for (i in 1..4) {
                            val gx = w * (i / 5f)
                            val gy = h * (i / 5f)
                            drawLine(gridColor, Offset(gx, 0f), Offset(gx, h), strokeWidth = 1.5f)
                            drawLine(gridColor, Offset(0f, gy), Offset(w, gy), strokeWidth = 1.5f)
                        }
                        // Main avenues
                        drawLine(
                            color = secondaryColor.copy(alpha = 0.3f),
                            start = Offset(0f, h * 0.45f),
                            end = Offset(w, h * 0.52f),
                            strokeWidth = 6f
                        )
                        drawLine(
                            color = secondaryColor.copy(alpha = 0.25f),
                            start = Offset(w * 0.42f, 0f),
                            end = Offset(w * 0.48f, h),
                            strokeWidth = 5f
                        )

                        // Geofence radius circle & pin
                        val pinCenter = Offset(w * pinNormX, h * pinNormY)
                        val visualRadiusPx = ((radiusMeters / 500f) * (minOf(w, h) * 0.28f))
                            .coerceIn(22f, minOf(w, h) * 0.44f)
                        drawCircle(
                            color = primaryColor.copy(alpha = 0.18f),
                            radius = visualRadiusPx,
                            center = pinCenter
                        )
                        drawCircle(
                            color = primaryColor.copy(alpha = 0.7f),
                            radius = visualRadiusPx,
                            center = pinCenter,
                            style = Stroke(
                                width = 3f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                            )
                        )
                        drawCircle(
                            color = Color.White,
                            radius = 14f,
                            center = pinCenter
                        )
                        drawCircle(
                            color = primaryColor,
                            radius = 10f,
                            center = pinCenter
                        )
                    }

                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilledTonalIconButton(
                            onClick = { zoomSpanDeg = (zoomSpanDeg * 0.6f).coerceAtLeast(0.004f) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom in")
                        }
                        FilledTonalIconButton(
                            onClick = { zoomSpanDeg = (zoomSpanDeg * 1.5f).coerceAtMost(0.15f) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Rounded.ZoomOut, contentDescription = "Zoom out")
                        }
                        FilledTonalIconButton(
                            onClick = {
                                onRequestCurrentLocation { lat, lng ->
                                    centerLat = lat
                                    centerLng = lng
                                    pinNormX = 0.5f
                                    pinNormY = 0.5f
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("map_center_current_location_btn")
                        ) {
                            Icon(Icons.Rounded.MyLocation, contentDescription = strings.useCurrentLocationBtn)
                        }
                    }
                }

                Text(
                    text = String.format(
                        Locale.US,
                        "%.5f, %.5f • %dm",
                        selectedLat,
                        selectedLng,
                        radiusMeters.roundToInt()
                    ),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                    color = MaterialTheme.colorScheme.primary
                )

                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text(strings.locationPlaceNameLabel) },
                    placeholder = { Text(strings.locationPlaceNameHint) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("map_picker_name_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(strings.cancel)
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val resolvedName = nameInput.trim().ifBlank {
                                String.format(Locale.US, "%.4f, %.4f", selectedLat, selectedLng)
                            }
                            onConfirm(selectedLat, selectedLng, resolvedName)
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("map_picker_confirm_btn")
                    ) {
                        Text(strings.locationMapConfirmBtn)
                    }
                }
            }
        }
    }
}

@Composable
fun FineLocationRationaleDialog(
    onConfirmAllow: () -> Unit,
    onDismissKeepTimeBased: () -> Unit
) {
    val arStrings = stringsFor(AppLanguage.ARABIC)
    AlertDialog(
        onDismissRequest = onDismissKeepTimeBased,
        modifier = Modifier.testTag("fine_location_rationale_dialog"),
        icon = {
            Icon(
                imageVector = Icons.Rounded.LocationOn,
                contentDescription = arStrings.locationFinePermDialogTitle,
                tint = StatusAmber
            )
        },
        title = { Text(arStrings.locationFinePermDialogTitle) },
        text = {
            Text(
                text = arStrings.locationFinePermDialogBody,
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirmAllow,
                modifier = Modifier.testTag("confirm_fine_location_btn")
            ) {
                Text(arStrings.locationPermAllowBtn)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismissKeepTimeBased,
                modifier = Modifier.testTag("dismiss_fine_location_btn")
            ) {
                Text(arStrings.locationPermKeepTimeBasedBtn)
            }
        }
    )
}

@Composable
fun BackgroundLocationRationaleDialog(
    onConfirmAllow: () -> Unit,
    onDismissKeepTimeBased: () -> Unit
) {
    val arStrings = stringsFor(AppLanguage.ARABIC)
    AlertDialog(
        onDismissRequest = onDismissKeepTimeBased,
        modifier = Modifier.testTag("background_location_rationale_dialog"),
        icon = {
            Icon(
                imageVector = Icons.Rounded.MyLocation,
                contentDescription = arStrings.locationBgPermDialogTitle,
                tint = StatusAmber
            )
        },
        title = { Text(arStrings.locationBgPermDialogTitle) },
        text = {
            Text(
                text = arStrings.locationBgPermDialogBody,
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirmAllow,
                modifier = Modifier.testTag("confirm_background_location_btn")
            ) {
                Text(arStrings.locationPermAllowBtn)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismissKeepTimeBased,
                modifier = Modifier.testTag("dismiss_background_location_btn")
            ) {
                Text(arStrings.locationPermKeepTimeBasedBtn)
            }
        }
    )
}
