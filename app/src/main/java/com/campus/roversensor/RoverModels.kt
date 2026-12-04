package com.campus.roversensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import kotlin.math.atan
import kotlin.math.roundToInt
import kotlin.math.tan

enum class CameraLens(val wireValue: String, val label: String) {
    BACK("BACK", "Back"),
    FRONT("FRONT", "Front"),
    OTHER("OTHER", "Other");

    companion object {
        fun fromWire(value: String?): CameraLens =
            entries.firstOrNull { it.wireValue == value } ?: BACK
    }
}

data class CameraLensOption(
    val id: String,
    val cameraId: String,
    val facing: CameraLens,
    val zoomRatio: Float = 1.0f,
    val label: String,
    val detail: String,
    val sensorRotationDeg: Int,
) {
    fun toCameraSelector(): CameraSelector {
        return CameraSelector.Builder()
            .addCameraFilter { available ->
                val matched = available.filter { info ->
                    extractCameraId(info) == cameraId
                }
                if (matched.isNotEmpty()) matched else available.take(1)
            }
            .build()
    }

    companion object {
        @OptIn(ExperimentalCamera2Interop::class)
        private fun extractCameraId(info: CameraInfo): String? = try {
            Camera2CameraInfo.from(info).cameraId
        } catch (_: Exception) {
            null
        }
    }
}

object CameraLensCatalog {
    @OptIn(ExperimentalCamera2Interop::class)
    fun discoverLenses(provider: ProcessCameraProvider): List<CameraLensOption> {
        val options = mutableListOf<CameraLensOption>()
        var hasDedicatedUltraWideBack = false

        val infos = provider.availableCameraInfos
        for (info in infos) {
            val c2 = try {
                Camera2CameraInfo.from(info)
            } catch (e: Exception) {
                Log.w("CameraLensCatalog", "Skipping non-Camera2 info", e)
                continue
            }
            val camId = c2.cameraId
            val facingInt = c2.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
            val facing = when (facingInt) {
                CameraCharacteristics.LENS_FACING_FRONT -> CameraLens.FRONT
                else -> CameraLens.BACK
            }
            val facingText = when (facingInt) {
                CameraCharacteristics.LENS_FACING_FRONT -> "Front"
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "External"
                else -> "Back"
            }

            val focals = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val physicalSize = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val eqFocalMm = if (focals != null && focals.isNotEmpty() && physicalSize != null && physicalSize.width > 0f) {
                // 35mm full-frame horizontal width is 36mm
                ((focals[0] / physicalSize.width) * 36f).roundToInt()
            } else {
                null
            }

            val lensRole = when {
                facingInt == CameraCharacteristics.LENS_FACING_FRONT -> "Selfie"
                eqFocalMm != null && eqFocalMm <= 18 -> {
                    hasDedicatedUltraWideBack = true
                    "Ultra-Wide"
                }
                eqFocalMm != null && eqFocalMm >= 48 -> "Telephoto"
                else -> "Wide"
            }

            val focalStr = if (eqFocalMm != null) "${eqFocalMm}mm eq" else "Default"
            options.add(
                CameraLensOption(
                    id = "cam_$camId",
                    cameraId = camId,
                    facing = facing,
                    zoomRatio = 1.0f,
                    label = "$facingText $lensRole",
                    detail = "ID $camId • $focalStr",
                    sensorRotationDeg = info.sensorRotationDegrees,
                ),
            )
        }

        // If a logical back camera supports < 0.9x optical ultra-wide zoom and no separate UW ID exists, expose it
        if (!hasDedicatedUltraWideBack) {
            for (info in infos) {
                val c2 = try {
                    Camera2CameraInfo.from(info)
                } catch (_: Exception) {
                    continue
                }
                val facingInt = c2.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
                if (facingInt != CameraCharacteristics.LENS_FACING_BACK) continue
                val minZoom = info.zoomState.value?.minZoomRatio ?: 1.0f
                if (minZoom < 0.92f) {
                    val camId = c2.cameraId
                    val zoomLabel = String.format(Locale.US, "%.1fx", minZoom)
                    options.add(
                        CameraLensOption(
                            id = "cam_${camId}_uw",
                            cameraId = camId,
                            facing = CameraLens.BACK,
                            zoomRatio = minZoom,
                            label = "Back Ultra-Wide ($zoomLabel)",
                            detail = "ID $camId • Logical $zoomLabel optical",
                            sensorRotationDeg = info.sensorRotationDegrees,
                        ),
                    )
                    break
                }
            }
        }

        return options
    }

    fun resolveSelection(
        config: StreamConfig,
        catalog: List<CameraLensOption>,
    ): CameraLensOption? {
        if (catalog.isEmpty()) return null
        if (config.cameraLens == CameraLens.OTHER && config.selectedLensId != null) {
            catalog.firstOrNull { it.id == config.selectedLensId }?.let { return it }
        }
        return when (config.cameraLens) {
            CameraLens.FRONT -> catalog.firstOrNull { it.facing == CameraLens.FRONT } ?: catalog.first()
            CameraLens.BACK -> catalog.firstOrNull { it.facing == CameraLens.BACK && it.zoomRatio == 1.0f }
                ?: catalog.firstOrNull { it.facing == CameraLens.BACK }
                ?: catalog.first()
            CameraLens.OTHER -> catalog.firstOrNull { it.id == config.selectedLensId } ?: catalog.first()
        }
    }
}

enum class MountOrientation(
    val wireValue: String,
    val label: String,
    val subtitle: String,
    private val mountDisplayDeg: Int,
) {
    PORTRAIT_UPRIGHT("PORTRAIT_UPRIGHT", "Portrait", "Back Fwd", 0),
    PORTRAIT_INVERTED("PORTRAIT_INVERTED", "Inverted", "Back Fwd", 180),
    LANDSCAPE_LEFT("LANDSCAPE_LEFT", "Land Left", "Back Fwd", 90),
    LANDSCAPE_RIGHT("LANDSCAPE_RIGHT", "Land Right", "Back Fwd", 270),
    FLAT_HORIZONTAL("FLAT_HORIZONTAL", "Flat Up", "Top Fwd", 0),
    FLAT_REVERSED("FLAT_REVERSED", "Flat Up", "USB Fwd", 180),
    SCREEN_FWD_PORTRAIT("SCREEN_FWD_PORTRAIT", "Portrait", "Screen Fwd", 0),
    SCREEN_FWD_LANDSCAPE("SCREEN_FWD_LANDSCAPE", "Land Left", "Screen Fwd", 90);

    fun rotationDegrees(effectiveFacing: CameraLens, sensorOrientationDeg: Int? = null): Int {
        val sensorDeg = sensorOrientationDeg ?: if (effectiveFacing == CameraLens.FRONT) 270 else 90
        return when (effectiveFacing) {
            CameraLens.FRONT -> (sensorDeg + mountDisplayDeg) % 360
            else -> (sensorDeg - mountDisplayDeg + 360) % 360
        }
    }

    fun remapAxes(): Pair<Int, Int> = when (this) {
        PORTRAIT_UPRIGHT -> SensorManager.AXIS_X to SensorManager.AXIS_MINUS_Z
        PORTRAIT_INVERTED -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Z
        LANDSCAPE_LEFT -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_MINUS_Z
        LANDSCAPE_RIGHT -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_Z
        FLAT_HORIZONTAL -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        FLAT_REVERSED -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
        SCREEN_FWD_PORTRAIT -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_Z
        SCREEN_FWD_LANDSCAPE -> SensorManager.AXIS_Y to SensorManager.AXIS_Z
    }

    companion object {
        fun fromWire(value: String?): MountOrientation =
            entries.firstOrNull { it.wireValue == value } ?: PORTRAIT_UPRIGHT
    }
}

enum class StreamResolution(val width: Int, val height: Int, val label: String) {
    R480X360(480, 360, "480×360"),
    R640X480(640, 480, "640×480");

    companion object {
        fun fromLabel(value: String?): StreamResolution =
            entries.firstOrNull { it.name == value } ?: R480X360
    }
}

enum class LevelGuideMode(val label: String, val targetPitchDeg: Float) {
    TARE_ZERO("0° Zero Tare", 0f),
    MOUNT_18_DEG("-18° Mount Guide", -18f);

    companion object {
        fun fromName(value: String?): LevelGuideMode =
            entries.firstOrNull { it.name == value } ?: TARE_ZERO
    }
}

data class StreamConfig(
    val serverIp: String = "100.64.0.1",
    val udpPort: Int = 5005,
    val resolution: StreamResolution = StreamResolution.R480X360,
    val bitrateKbps: Int = 650,
    val cameraLens: CameraLens = CameraLens.BACK,
    val selectedLensId: String? = null,
    val selectedCameraId: String? = null,
    val selectedZoomRatio: Float = 1.0f,
    val effectiveLensFacing: CameraLens = CameraLens.BACK,
    val mountOrientation: MountOrientation = MountOrientation.PORTRAIT_UPRIGHT,
    val pitchTareDeg: Float = 0f,
    val levelGuideMode: LevelGuideMode = LevelGuideMode.TARE_ZERO,
    val viewfinderEnabled: Boolean = false,
    val keepScreenOn: Boolean = true,
) {
    fun toCameraSelector(): CameraSelector {
        val targetCamId = selectedCameraId
        if (cameraLens == CameraLens.OTHER && !targetCamId.isNullOrEmpty()) {
            return CameraSelector.Builder()
                .addCameraFilter { infos ->
                    val matched = infos.filter { info ->
                        runCatching { Camera2CameraInfo.from(info).cameraId }.getOrNull() == targetCamId
                    }
                    if (matched.isNotEmpty()) matched else infos.take(1)
                }
                .build()
        }
        return when (effectiveLensFacing) {
            CameraLens.FRONT -> CameraSelector.DEFAULT_FRONT_CAMERA
            else -> CameraSelector.DEFAULT_BACK_CAMERA
        }
    }
}

data class TelemetrySnapshot(
    val isStreaming: Boolean = false,
    val videoFps: Float = 0f,
    val bandwidthKbps: Float = 0f,
    val yawDeg: Float = 0f,
    val rawPitchDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val gpsAccuracyM: Float = 0f,
    val speedMps: Float = 0f,
    val hasGpsFix: Boolean = false,
    val batteryPct: Int = 100,
    val thermalStatus: Int = 0,
    val activeMount: MountOrientation = MountOrientation.PORTRAIT_UPRIGHT,
    val activeLens: CameraLens = CameraLens.BACK,
    val activeLensLabel: String = "Back Wide",
    val activeRotDeg: Int = 90,
    val pitchTareDeg: Float = 0f,
    val packetsSent: Long = 0L,
    val errorMessage: String? = null,
)

object ValidationUtil {
    private val ipv4Regex = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
    private val hostnameRegex = Regex("""^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$""")

    fun validateHostOrIp(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "Enter Tailscale IP or hostname"
        if (trimmed.any { it.isWhitespace() }) return "Host cannot contain spaces"
        val ipMatch = ipv4Regex.matchEntire(trimmed)
        if (ipMatch != null) {
            val validOctets = ipMatch.groupValues.drop(1).all { part ->
                val num = part.toIntOrNull()
                num != null && num in 0..255
            }
            return if (validOctets) null else "Invalid IPv4 octet (0-255)"
        }
        return if (hostnameRegex.matches(trimmed)) null else "Invalid IP or hostname"
    }

    fun validatePort(portText: String): String? {
        val trimmed = portText.trim()
        if (trimmed.isEmpty()) return "Required"
        val parsed = trimmed.toIntOrNull() ?: return "Invalid"
        return if (parsed in 1..65535) null else "1–65535"
    }
}

object ImuMath {
    data class EulerAngles(val yawDeg: Float, val rawPitchDeg: Float, val rollDeg: Float)

    fun selectBestRotationSensor(sensorManager: SensorManager): Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    fun computeAngles(
        rotationVector: FloatArray,
        mount: MountOrientation,
    ): EulerAngles {
        val rotMatrix = FloatArray(9)
        val remappedMatrix = FloatArray(9)
        val orientation = FloatArray(3)
        SensorManager.getRotationMatrixFromVector(rotMatrix, rotationVector)
        val (axisX, axisY) = mount.remapAxes()
        SensorManager.remapCoordinateSystem(rotMatrix, axisX, axisY, remappedMatrix)
        SensorManager.getOrientation(remappedMatrix, orientation)

        val yaw = ((Math.toDegrees(orientation[0].toDouble()) + 360.0) % 360.0).toFloat()
        val rawPitch = Math.toDegrees(-orientation[1].toDouble()).toFloat()
        val roll = Math.toDegrees(orientation[2].toDouble()).toFloat()
        return EulerAngles(
            yawDeg = round1(yaw),
            rawPitchDeg = round1(rawPitch),
            rollDeg = round1(roll),
        )
    }

    fun round1(value: Float): Float = (value * 10f).roundToInt() / 10f
}

object RoverPrefs {
    private const val PREFS_NAME = "rover_sensor_prefs"
    private const val KEY_IP = "server_ip"
    private const val KEY_PORT = "udp_port"
    private const val KEY_RES = "resolution"
    private const val KEY_BITRATE = "bitrate_kbps"
    private const val KEY_LENS = "camera_lens"
    private const val KEY_SELECTED_LENS_ID = "selected_lens_id"
    private const val KEY_SELECTED_CAM_ID = "selected_camera_id"
    private const val KEY_SELECTED_ZOOM = "selected_zoom_ratio"
    private const val KEY_EFFECTIVE_FACING = "effective_lens_facing"
    private const val KEY_MOUNT = "mount_orientation"
    private const val KEY_PITCH_TARE = "pitch_tare_deg"
    private const val KEY_GUIDE_MODE = "level_guide_mode"
    private const val KEY_VIEWFINDER = "viewfinder_enabled"
    private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"

    fun load(context: Context): StreamConfig {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lens = CameraLens.fromWire(p.getString(KEY_LENS, null))
        val effectiveFacing = CameraLens.fromWire(p.getString(KEY_EFFECTIVE_FACING, lens.wireValue))
        return StreamConfig(
            serverIp = p.getString(KEY_IP, "100.64.0.1") ?: "100.64.0.1",
            udpPort = p.getInt(KEY_PORT, 5005).coerceIn(1, 65535),
            resolution = StreamResolution.fromLabel(p.getString(KEY_RES, null)),
            bitrateKbps = p.getInt(KEY_BITRATE, 650).coerceIn(400, 1500),
            cameraLens = lens,
            selectedLensId = p.getString(KEY_SELECTED_LENS_ID, null),
            selectedCameraId = p.getString(KEY_SELECTED_CAM_ID, null),
            selectedZoomRatio = p.getFloat(KEY_SELECTED_ZOOM, 1.0f),
            effectiveLensFacing = if (effectiveFacing == CameraLens.FRONT) CameraLens.FRONT else CameraLens.BACK,
            mountOrientation = MountOrientation.fromWire(p.getString(KEY_MOUNT, null)),
            pitchTareDeg = p.getFloat(KEY_PITCH_TARE, 0f),
            levelGuideMode = LevelGuideMode.fromName(p.getString(KEY_GUIDE_MODE, null)),
            viewfinderEnabled = p.getBoolean(KEY_VIEWFINDER, false),
            keepScreenOn = p.getBoolean(KEY_KEEP_SCREEN_ON, true),
        )
    }

    fun save(context: Context, config: StreamConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_IP, config.serverIp.trim())
            .putInt(KEY_PORT, config.udpPort.coerceIn(1, 65535))
            .putString(KEY_RES, config.resolution.name)
            .putInt(KEY_BITRATE, config.bitrateKbps.coerceIn(400, 1500))
            .putString(KEY_LENS, config.cameraLens.wireValue)
            .putString(KEY_SELECTED_LENS_ID, config.selectedLensId)
            .putString(KEY_SELECTED_CAM_ID, config.selectedCameraId)
            .putFloat(KEY_SELECTED_ZOOM, config.selectedZoomRatio)
            .putString(KEY_EFFECTIVE_FACING, config.effectiveLensFacing.wireValue)
            .putString(KEY_MOUNT, config.mountOrientation.wireValue)
            .putFloat(KEY_PITCH_TARE, config.pitchTareDeg)
            .putString(KEY_GUIDE_MODE, config.levelGuideMode.name)
            .putBoolean(KEY_VIEWFINDER, config.viewfinderEnabled)
            .putBoolean(KEY_KEEP_SCREEN_ON, config.keepScreenOn)
            .apply()
    }
}

object RoverStateHolder {
    private val _telemetry = MutableStateFlow(TelemetrySnapshot())
    val telemetry: StateFlow<TelemetrySnapshot> = _telemetry.asStateFlow()

    private val _availableLenses = MutableStateFlow<List<CameraLensOption>>(emptyList())
    val availableLenses: StateFlow<List<CameraLensOption>> = _availableLenses.asStateFlow()

    @Volatile
    var localSurfaceProvider: Preview.SurfaceProvider? = null
        private set

    @Volatile
    var onPreviewProviderChanged: (() -> Unit)? = null

    fun setPreviewSurfaceProvider(provider: Preview.SurfaceProvider?) {
        localSurfaceProvider = provider
        onPreviewProviderChanged?.invoke()
    }

    fun updateAvailableLenses(lenses: List<CameraLensOption>) {
        if (lenses.isNotEmpty()) {
            _availableLenses.value = lenses
        }
    }

    fun updateTelemetry(transform: (TelemetrySnapshot) -> TelemetrySnapshot) {
        _telemetry.update(transform)
    }
}

fun formatThermalLabel(status: Int): String = when (status) {
    0 -> "NONE"
    1 -> "LIGHT"
    2 -> "MODERATE"
    3 -> "SEVERE"
    4 -> "CRITICAL"
    5 -> "EMERGENCY"
    6 -> "SHUTDOWN"
    else -> String.format(Locale.US, "T%d", status)
}
