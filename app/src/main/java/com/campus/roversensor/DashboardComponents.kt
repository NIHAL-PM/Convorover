package com.campus.roversensor

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Cameraswitch
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.GpsFixed
import androidx.compose.material.icons.outlined.GpsNotFixed
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SlateOutline
import com.example.ui.theme.SlateSurface
import com.example.ui.theme.SlateSurfaceElevated
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.util.Locale
import kotlin.math.abs

@Composable
fun AttitudeCalibrationCard(
    telemetry: TelemetrySnapshot,
    config: StreamConfig,
    onModeChange: (LevelGuideMode) -> Unit,
    onTarePitch: () -> Unit,
    onResetTare: () -> Unit,
) {
    val displayedPitch = if (config.levelGuideMode == LevelGuideMode.MOUNT_18_DEG) {
        telemetry.rawPitchDeg
    } else {
        telemetry.pitchDeg
    }
    val targetAngle = config.levelGuideMode.targetPitchDeg
    val delta = displayedPitch - targetAngle
    val isLocked = abs(delta) <= 1.5f
    val accentColor by animateColorAsState(
        targetValue = if (isLocked) SignalEmerald else TelemetryCyan,
        label = "pitch_lock_color",
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = SlateSurface),
        border = BorderStroke(1.dp, if (isLocked) SignalEmerald.copy(alpha = 0.5f) else SlateOutline),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Explore,
                        contentDescription = "IMU Attitude",
                        tint = accentColor,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "IMU ATTITUDE & MOUNT LEVEL",
                        style = MaterialTheme.typography.labelLarge,
                        color = TextPrimary,
                    )
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isLocked) EmeraldContainer else SlateSurfaceElevated,
                    border = BorderStroke(1.dp, if (isLocked) SignalEmerald else SlateOutline),
                ) {
                    Text(
                        text = if (isLocked) "LOCKED" else String.format(Locale.US, "%+.1f°", delta),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isLocked) SignalEmerald else TextSecondary,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricMiniBox(
                    label = "YAW",
                    value = String.format(Locale.US, "%05.1f°", telemetry.yawDeg),
                    accent = TelemetryCyan,
                    modifier = Modifier.weight(1f),
                )
                MetricMiniBox(
                    label = if (config.levelGuideMode == LevelGuideMode.MOUNT_18_DEG) "RAW PITCH" else "REL PITCH",
                    value = String.format(Locale.US, "%+.1f°", displayedPitch),
                    accent = accentColor,
                    modifier = Modifier.weight(1f),
                )
                MetricMiniBox(
                    label = "ROLL",
                    value = String.format(Locale.US, "%+.1f°", telemetry.rollDeg),
                    accent = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
            }

            PitchHorizonBar(
                currentPitch = displayedPitch,
                targetPitch = targetAngle,
                isLocked = isLocked,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LevelGuideMode.entries.forEach { mode ->
                    val selected = config.levelGuideMode == mode
                    SelectablePill(
                        label = mode.label,
                        selected = selected,
                        onClick = { onModeChange(mode) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("guide_mode_${mode.name.lowercase()}"),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onTarePitch,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("tare_pitch_button"),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, SignalEmerald),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = EmeraldContainer.copy(alpha = 0.45f),
                        contentColor = SignalEmerald,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Tare Pitch (Set 0°)",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (abs(config.pitchTareDeg) > 0.05f) {
                    OutlinedButton(
                        onClick = onResetTare,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("reset_tare_button"),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, SlateOutline),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.RestartAlt,
                            contentDescription = "Reset Tare",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = String.format(Locale.US, "%.1f°", config.pitchTareDeg),
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PitchHorizonBar(
    currentPitch: Float,
    targetPitch: Float,
    isLocked: Boolean,
) {
    val animatedPitch by animateFloatAsState(
        targetValue = currentPitch.coerceIn(-35f, 35f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pitch_needle",
    )

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp),
        ) {
            val w = size.width
            val h = size.height
            val trackH = 8.dp.toPx()
            val topY = (h - trackH) / 2f

            drawRoundRect(
                color = ObsidianBg,
                topLeft = Offset(0f, topY),
                size = Size(w, trackH),
                cornerRadius = CornerRadius(trackH / 2f),
            )

            fun degToX(deg: Float): Float = ((deg + 35f) / 70f).coerceIn(0f, 1f) * w

            val zoneStart = degToX(targetPitch - 1.5f)
            val zoneEnd = degToX(targetPitch + 1.5f)
            drawRoundRect(
                color = SignalEmerald.copy(alpha = 0.28f),
                topLeft = Offset(zoneStart, topY - 2.dp.toPx()),
                size = Size((zoneEnd - zoneStart).coerceAtLeast(6.dp.toPx()), trackH + 4.dp.toPx()),
                cornerRadius = CornerRadius(4.dp.toPx()),
            )

            val targetX = degToX(targetPitch)
            drawLine(
                color = SignalEmerald,
                start = Offset(targetX, 2.dp.toPx()),
                end = Offset(targetX, h - 2.dp.toPx()),
                strokeWidth = 2.dp.toPx(),
            )

            val needleX = degToX(animatedPitch)
            drawCircle(
                color = if (isLocked) SignalEmerald else AmberWarning,
                radius = 7.dp.toPx(),
                center = Offset(needleX, h / 2f),
            )
            drawCircle(
                color = ObsidianBg,
                radius = 2.5.dp.toPx(),
                center = Offset(needleX, h / 2f),
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("-35° DOWN", style = MaterialTheme.typography.labelSmall, color = TextMuted)
            Text(
                text = String.format(Locale.US, "TARGET %.0f°", targetPitch),
                style = MaterialTheme.typography.labelSmall,
                color = SignalEmerald,
            )
            Text("+35° RAMP", style = MaterialTheme.typography.labelSmall, color = TextMuted)
        }
    }
}

@Composable
fun TelemetryGridCards(telemetry: TelemetrySnapshot) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TelemetryStatCard(
                title = "VIDEO LINK",
                primaryValue = String.format(Locale.US, "%.1f FPS", telemetry.videoFps),
                secondaryValue = String.format(
                    Locale.US,
                    "%.0f kbps • ROT %d°",
                    telemetry.bandwidthKbps,
                    telemetry.activeRotDeg,
                ),
                icon = Icons.Outlined.Speed,
                accent = if (telemetry.isStreaming && telemetry.videoFps > 5f) SignalEmerald else TelemetryCyan,
                badgeText = if (telemetry.activeLens == CameraLens.FRONT) "FRONT MIRROR" else telemetry.activeLensLabel,
                badgeAccent = if (telemetry.activeLens == CameraLens.FRONT) AmberWarning else TelemetryCyan,
                badgeBg = if (telemetry.activeLens == CameraLens.FRONT) AmberContainer else SlateSurfaceElevated,
                modifier = Modifier.weight(1f),
            )

            val thermColor = when {
                telemetry.thermalStatus >= 3 -> CrimsonAlert
                telemetry.thermalStatus >= 1 -> AmberWarning
                else -> SignalEmerald
            }
            TelemetryStatCard(
                title = "POWER & THERMAL",
                primaryValue = "${telemetry.batteryPct}%",
                secondaryValue = "THERM: ${formatThermalLabel(telemetry.thermalStatus)}",
                icon = if (telemetry.thermalStatus >= 2) Icons.Outlined.Thermostat else Icons.Outlined.BatteryChargingFull,
                accent = thermColor,
                modifier = Modifier.weight(1f),
            )
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = SlateSurface),
            border = BorderStroke(1.dp, SlateOutline),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (telemetry.hasGpsFix) Icons.Outlined.GpsFixed else Icons.Outlined.GpsNotFixed,
                        contentDescription = "GPS Status",
                        tint = if (telemetry.hasGpsFix) SignalEmerald else AmberWarning,
                        modifier = Modifier.size(22.dp),
                    )
                    Column {
                        Text(
                            text = if (telemetry.hasGpsFix) {
                                String.format(Locale.US, "%.6f, %.6f", telemetry.lat, telemetry.lon)
                            } else {
                                "Waiting for GPS lock..."
                            },
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextPrimary,
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "ACC ±%.1fm • SPD %.2f m/s • PKTS %d",
                                telemetry.gpsAccuracyM,
                                telemetry.speedMps,
                                telemetry.packetsSent,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MountAndStreamSettingsCard(
    config: StreamConfig,
    portText: String,
    ipError: String?,
    portError: String?,
    availableLenses: List<CameraLensOption>,
    isStreaming: Boolean,
    onIpChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onLensSelect: (CameraLens) -> Unit,
    onLensOptionSelect: (CameraLensOption) -> Unit,
    onMountSelect: (MountOrientation) -> Unit,
    onResolutionSelect: (StreamResolution) -> Unit,
    onBitrateChange: (Int) -> Unit,
    onBitrateCommit: () -> Unit,
) {
    var lensMenuExpanded by remember { mutableStateOf(false) }

    val resolvedLensOption = remember(config, availableLenses) {
        CameraLensCatalog.resolveSelection(config, availableLenses)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = SlateSurface),
        border = BorderStroke(1.dp, SlateOutline),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "MOUNT, CAMERA & UDP TARGET",
                    style = MaterialTheme.typography.labelLarge,
                    color = TextPrimary,
                )
                Text(
                    text = if (isStreaming) "LIVE SYNC" else "PREFLIGHT",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isStreaming) SignalEmerald else TextMuted,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = config.serverIp,
                    onValueChange = onIpChange,
                    label = { Text("Tailscale IP (100.x.y.z)") },
                    singleLine = true,
                    isError = ipError != null,
                    supportingText = ipError?.let { msg -> { Text(msg, color = CrimsonAlert) } },
                    modifier = Modifier
                        .weight(1.7f)
                        .testTag("server_ip_input"),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SignalEmerald,
                        unfocusedBorderColor = SlateOutline,
                        errorBorderColor = CrimsonAlert,
                        focusedLabelColor = SignalEmerald,
                        unfocusedLabelColor = TextSecondary,
                    ),
                )

                OutlinedTextField(
                    value = portText,
                    onValueChange = onPortChange,
                    label = { Text("UDP Port") },
                    singleLine = true,
                    isError = portError != null,
                    supportingText = portError?.let { msg -> { Text(msg, color = CrimsonAlert) } },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("udp_port_input"),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SignalEmerald,
                        unfocusedBorderColor = SlateOutline,
                        errorBorderColor = CrimsonAlert,
                        focusedLabelColor = SignalEmerald,
                        unfocusedLabelColor = TextSecondary,
                    ),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.Cameraswitch,
                            contentDescription = null,
                            tint = TextSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text("Camera Lens", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    }
                    if (config.effectiveLensFacing == CameraLens.FRONT) {
                        Text(
                            text = "Linux mirrors path_offset",
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberWarning,
                        )
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CameraLens.entries.forEach { lens ->
                        val accent = when (lens) {
                            CameraLens.FRONT -> AmberWarning
                            CameraLens.OTHER -> TelemetryCyan
                            CameraLens.BACK -> SignalEmerald
                        }
                        SelectablePill(
                            label = lens.label,
                            selected = config.cameraLens == lens,
                            onClick = {
                                onLensSelect(lens)
                                if (lens == CameraLens.OTHER && availableLenses.isNotEmpty()) {
                                    lensMenuExpanded = true
                                }
                            },
                            accent = accent,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("lens_selector_${lens.name.lowercase()}"),
                        )
                    }
                }

                Box(modifier = Modifier.fillMaxWidth()) {
                    val activeAccent = if (config.effectiveLensFacing == CameraLens.FRONT) AmberWarning else TelemetryCyan
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { lensMenuExpanded = true }
                            .testTag("lens_dropdown_button"),
                        shape = RoundedCornerShape(10.dp),
                        color = ObsidianBg,
                        border = BorderStroke(1.dp, activeAccent.copy(alpha = 0.6f)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = resolvedLensOption?.label ?: when (config.cameraLens) {
                                        CameraLens.FRONT -> "Front Camera (Default)"
                                        CameraLens.BACK -> "Back Main Camera (Default)"
                                        CameraLens.OTHER -> "Tap to choose specific lens"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontSize = 13.sp,
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = resolvedLensOption?.detail
                                        ?: if (availableLenses.isEmpty()) "Grant Camera permission to scan lenses" else "${availableLenses.size} lenses detected",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.Outlined.ArrowDropDown,
                                contentDescription = "Open Camera Lens Selection Menu",
                                tint = activeAccent,
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = lensMenuExpanded,
                        onDismissRequest = { lensMenuExpanded = false },
                        modifier = Modifier.background(SlateSurfaceElevated),
                    ) {
                        if (availableLenses.isEmpty()) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "No extra lenses scanned yet (grant Camera permission)",
                                        color = TextSecondary,
                                    )
                                },
                                onClick = { lensMenuExpanded = false },
                            )
                        } else {
                            availableLenses.forEach { option ->
                                val isCurrent = resolvedLensOption?.id == option.id
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = option.label,
                                                    color = if (isCurrent) SignalEmerald else TextPrimary,
                                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                                )
                                                Text(
                                                    text = option.detail,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = TextSecondary,
                                                )
                                            }
                                            if (isCurrent) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Check,
                                                    contentDescription = "Selected",
                                                    tint = SignalEmerald,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    },
                                    onClick = {
                                        lensMenuExpanded = false
                                        onLensOptionSelect(option)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val previewRot = config.mountOrientation.rotationDegrees(
                    config.effectiveLensFacing,
                    resolvedLensOption?.sensorRotationDeg,
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Mount Orientation (8 Modes)", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    Text(
                        text = "rot: $previewRot°",
                        style = MaterialTheme.typography.labelSmall,
                        color = TelemetryCyan,
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    maxItemsInEachRow = 2,
                ) {
                    MountOrientation.entries.forEach { mount ->
                        MountOptionPill(
                            title = mount.label,
                            subtitle = mount.subtitle,
                            selected = config.mountOrientation == mount,
                            onClick = { onMountSelect(mount) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("mount_selector_${mount.name.lowercase()}"),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("H.264 Resolution (20 FPS CBR)", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StreamResolution.entries.forEach { res ->
                        SelectablePill(
                            label = res.label,
                            selected = config.resolution == res,
                            onClick = { onResolutionSelect(res) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("res_selector_${res.width}x${res.height}"),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Target Bitrate", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    Text(
                        text = "${config.bitrateKbps} kbps",
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = SignalEmerald,
                    )
                }
                Slider(
                    value = config.bitrateKbps.toFloat(),
                    onValueChange = { onBitrateChange((it / 50f).toInt() * 50) },
                    onValueChangeFinished = onBitrateCommit,
                    valueRange = 400f..1500f,
                    steps = 21,
                    modifier = Modifier.testTag("bitrate_slider"),
                    colors = SliderDefaults.colors(
                        thumbColor = SignalEmerald,
                        activeTrackColor = SignalEmerald,
                        inactiveTrackColor = SlateSurfaceElevated,
                    ),
                )
            }
        }
    }
}

@Composable
private fun MountOptionPill(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .height(50.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) TelemetryCyan.copy(alpha = 0.16f) else ObsidianBg,
        border = BorderStroke(1.dp, if (selected) TelemetryCyan else SlateOutline),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontSize = 12.sp,
                color = if (selected) TelemetryCyan else TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = if (selected) TelemetryCyan.copy(alpha = 0.85f) else TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MetricMiniBox(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(ObsidianBg)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = TextMuted)
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = accent,
            maxLines = 1,
        )
    }
}

@Composable
private fun TelemetryStatCard(
    title: String,
    primaryValue: String,
    secondaryValue: String,
    icon: ImageVector,
    accent: Color,
    badgeText: String? = null,
    badgeAccent: Color = AmberWarning,
    badgeBg: Color = AmberContainer,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = SlateSurface),
        border = BorderStroke(1.dp, SlateOutline),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = title, style = MaterialTheme.typography.labelSmall, color = TextMuted)
                Icon(imageVector = icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
            }
            Text(
                text = primaryValue,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
            )
            Text(
                text = secondaryValue,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (badgeText != null) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = badgeBg,
                ) {
                    Text(
                        text = badgeText,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = badgeAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun SelectablePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = SignalEmerald,
) {
    Surface(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) accent.copy(alpha = 0.16f) else ObsidianBg,
        border = BorderStroke(1.dp, if (selected) accent else SlateOutline),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontSize = 12.sp,
                color = if (selected) accent else TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun StatusDot(active: Boolean) {
    Box(
        modifier = Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(if (active) SignalEmerald else TextMuted),
    )
}
