package com.campus.roversensor

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.util.Size
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.ScreenLockPortrait
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.RoverSensorTheme
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SlateOutline
import com.example.ui.theme.SlateSurface
import com.example.ui.theme.SlateSurfaceElevated
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RoverSensorTheme {
                RoverDashboardScreen(
                    onUpdateKeepScreenOn = { keepOn ->
                        if (keepOn) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun RoverDashboardScreen(
    onUpdateKeepScreenOn: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var config by remember { mutableStateOf(RoverPrefs.load(context)) }
    var portText by remember { mutableStateOf(config.udpPort.toString()) }
    var pendingStartAfterPermission by remember { mutableStateOf(false) }
    var idleCameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val telemetry by RoverStateHolder.telemetry.collectAsStateWithLifecycle()
    val availableLenses by RoverStateHolder.availableLenses.collectAsStateWithLifecycle()

    val ipError = remember(config.serverIp) { ValidationUtil.validateHostOrIp(config.serverIp) }
    val portError = remember(portText) { ValidationUtil.validatePort(portText) }
    val isConfigValid = ipError == null && portError == null

    val requiredPermissions = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    var missingPermissions by remember {
        mutableStateOf(computeMissingPermissions(context, requiredPermissions))
    }

    fun persistAndNotify(updated: StreamConfig) {
        config = updated
        RoverPrefs.save(context, updated)
        if (telemetry.isStreaming) {
            val intent = Intent(context, RoverSensorService::class.java).apply {
                action = RoverSensorService.ACTION_UPDATE_CONFIG
            }
            context.startService(intent)
        }
    }

    fun startStreamService() {
        if (!isConfigValid) {
            RoverStateHolder.updateTelemetry {
                it.copy(errorMessage = ipError ?: portError ?: "Invalid target configuration")
            }
            return
        }
        RoverPrefs.save(context, config)
        if (!telemetry.isStreaming && config.viewfinderEnabled) {
            idleCameraProvider?.unbindAll()
        }
        val intent = Intent(context, RoverSensorService::class.java).apply {
            action = RoverSensorService.ACTION_START
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun stopStreamService() {
        val intent = Intent(context, RoverSensorService::class.java).apply {
            action = RoverSensorService.ACTION_STOP
        }
        context.startService(intent)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        missingPermissions = computeMissingPermissions(context, requiredPermissions)
        if (missingPermissions.isEmpty() && pendingStartAfterPermission) {
            pendingStartAfterPermission = false
            startStreamService()
        } else {
            pendingStartAfterPermission = false
        }
    }

    LaunchedEffect(config.keepScreenOn) {
        onUpdateKeepScreenOn(config.keepScreenOn)
    }

    // Discover all physical/logical camera lenses on launch & once Camera permission is granted
    LaunchedEffect(missingPermissions, telemetry.isStreaming) {
        val hasCamera = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasCamera) {
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener(
                {
                    try {
                        val provider = future.get()
                        idleCameraProvider = provider
                        val lenses = CameraLensCatalog.discoverLenses(provider)
                        RoverStateHolder.updateAvailableLenses(lenses)
                    } catch (e: Exception) {
                        Log.w("MainActivity", "Lens discovery skipped: ${e.message}")
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
        }
    }

    // Idle foreground IMU + battery/thermal sampler so mount leveling & tare work before starting stream
    DisposableEffect(
        lifecycleOwner,
        telemetry.isStreaming,
        config.mountOrientation,
        config.pitchTareDeg,
        config.effectiveLensFacing,
        config.selectedLensId,
    ) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        var lastUiUpdateMs = 0L
        val resolvedOpt = CameraLensCatalog.resolveSelection(config, availableLenses)

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (telemetry.isStreaming) return
                if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR &&
                    event.sensor.type != Sensor.TYPE_GAME_ROTATION_VECTOR
                ) {
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastUiUpdateMs < 50L) return
                lastUiUpdateMs = now

                val angles = ImuMath.computeAngles(event.values, config.mountOrientation)
                val bat = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    .coerceIn(0, 100)
                val therm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    powerManager.currentThermalStatus
                } else {
                    0
                }
                RoverStateHolder.updateTelemetry {
                    it.copy(
                        yawDeg = angles.yawDeg,
                        rawPitchDeg = angles.rawPitchDeg,
                        pitchDeg = ImuMath.round1(angles.rawPitchDeg - config.pitchTareDeg),
                        rollDeg = angles.rollDeg,
                        batteryPct = bat,
                        thermalStatus = therm,
                        activeMount = config.mountOrientation,
                        activeLens = config.effectiveLensFacing,
                        activeLensLabel = resolvedOpt?.label ?: config.effectiveLensFacing.label,
                        activeRotDeg = config.mountOrientation.rotationDegrees(
                            config.effectiveLensFacing,
                            resolvedOpt?.sensorRotationDeg,
                        ),
                        pitchTareDeg = config.pitchTareDeg,
                    )
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                missingPermissions = computeMissingPermissions(context, requiredPermissions)
                if (!telemetry.isStreaming) {
                    ImuMath.selectBestRotationSensor(sensorManager)?.let {
                        sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
                    }
                }
            } else if (event == Lifecycle.Event.ON_PAUSE) {
                sensorManager.unregisterListener(listener)
            }
        }

        lifecycleOwner.lifecycle.addObserver(observer)
        if (!telemetry.isStreaming && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            ImuMath.selectBestRotationSensor(sensorManager)?.let {
                sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
            }
        }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            sensorManager.unregisterListener(listener)
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg),
        containerColor = ObsidianBg,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DashboardHeader(
                    isStreaming = telemetry.isStreaming,
                    viewfinderEnabled = config.viewfinderEnabled,
                    keepScreenOn = config.keepScreenOn,
                    onToggleViewfinder = {
                        persistAndNotify(config.copy(viewfinderEnabled = !config.viewfinderEnabled))
                    },
                    onToggleKeepScreenOn = {
                        persistAndNotify(config.copy(keepScreenOn = !config.keepScreenOn))
                    },
                )

                if (missingPermissions.isNotEmpty()) {
                    PermissionBanner(
                        missingCount = missingPermissions.size,
                        onGrantClick = {
                            pendingStartAfterPermission = false
                            permissionLauncher.launch(missingPermissions.toTypedArray())
                        },
                    )
                }

                telemetry.errorMessage?.let { err ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = CrimsonContainer,
                        border = BorderStroke(1.dp, CrimsonAlert),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = CrimsonAlert)
                            Text(text = err, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                        }
                    }
                }

                AnimatedVisibility(visible = config.viewfinderEnabled && !missingPermissions.contains(Manifest.permission.CAMERA)) {
                    LocalViewfinderCard(
                        config = config,
                        availableLenses = availableLenses,
                        isStreaming = telemetry.isStreaming,
                        onCameraProviderReady = { idleCameraProvider = it },
                    )
                }

                AttitudeCalibrationCard(
                    telemetry = telemetry,
                    config = config,
                    onModeChange = { mode ->
                        persistAndNotify(config.copy(levelGuideMode = mode))
                    },
                    onTarePitch = {
                        val tare = telemetry.rawPitchDeg
                        persistAndNotify(config.copy(pitchTareDeg = tare))
                        RoverStateHolder.updateTelemetry {
                            it.copy(pitchTareDeg = tare, pitchDeg = 0f)
                        }
                    },
                    onResetTare = {
                        persistAndNotify(config.copy(pitchTareDeg = 0f))
                        RoverStateHolder.updateTelemetry {
                            it.copy(pitchTareDeg = 0f, pitchDeg = it.rawPitchDeg)
                        }
                    },
                )

                TelemetryGridCards(telemetry = telemetry)

                MountAndStreamSettingsCard(
                    config = config,
                    portText = portText,
                    ipError = ipError,
                    portError = portError,
                    availableLenses = availableLenses,
                    isStreaming = telemetry.isStreaming,
                    onIpChange = { rawIp ->
                        config = config.copy(serverIp = rawIp)
                        if (ValidationUtil.validateHostOrIp(rawIp) == null) {
                            persistAndNotify(config)
                        }
                    },
                    onPortChange = { rawPort ->
                        val digits = rawPort.filter { it.isDigit() }.take(5)
                        portText = digits
                        val parsed = digits.toIntOrNull()
                        if (parsed != null && parsed in 1..65535) {
                            persistAndNotify(config.copy(udpPort = parsed))
                        }
                    },
                    onLensSelect = { lens ->
                        val updated = when (lens) {
                            CameraLens.BACK -> {
                                val opt = availableLenses.firstOrNull {
                                    it.facing == CameraLens.BACK && it.zoomRatio == 1.0f
                                } ?: availableLenses.firstOrNull { it.facing == CameraLens.BACK }
                                config.copy(
                                    cameraLens = CameraLens.BACK,
                                    selectedLensId = opt?.id,
                                    selectedCameraId = opt?.cameraId,
                                    selectedZoomRatio = opt?.zoomRatio ?: 1.0f,
                                    effectiveLensFacing = CameraLens.BACK,
                                )
                            }
                            CameraLens.FRONT -> {
                                val opt = availableLenses.firstOrNull {
                                    it.facing == CameraLens.FRONT && it.zoomRatio == 1.0f
                                } ?: availableLenses.firstOrNull { it.facing == CameraLens.FRONT }
                                config.copy(
                                    cameraLens = CameraLens.FRONT,
                                    selectedLensId = opt?.id,
                                    selectedCameraId = opt?.cameraId,
                                    selectedZoomRatio = opt?.zoomRatio ?: 1.0f,
                                    effectiveLensFacing = CameraLens.FRONT,
                                )
                            }
                            CameraLens.OTHER -> {
                                val defaultPrimaryBack = availableLenses.firstOrNull {
                                    it.facing == CameraLens.BACK && it.zoomRatio == 1.0f
                                }
                                val defaultPrimaryFront = availableLenses.firstOrNull {
                                    it.facing == CameraLens.FRONT && it.zoomRatio == 1.0f
                                }
                                val opt = availableLenses.firstOrNull { it.id == config.selectedLensId }
                                    ?: availableLenses.firstOrNull {
                                        it.id != defaultPrimaryBack?.id && it.id != defaultPrimaryFront?.id
                                    }
                                    ?: availableLenses.firstOrNull()
                                config.copy(
                                    cameraLens = CameraLens.OTHER,
                                    selectedLensId = opt?.id ?: config.selectedLensId,
                                    selectedCameraId = opt?.cameraId ?: config.selectedCameraId,
                                    selectedZoomRatio = opt?.zoomRatio ?: config.selectedZoomRatio,
                                    effectiveLensFacing = opt?.facing ?: config.effectiveLensFacing,
                                )
                            }
                        }
                        persistAndNotify(updated)
                    },
                    onLensOptionSelect = { option ->
                        val primaryBackId = availableLenses.firstOrNull {
                            it.facing == CameraLens.BACK && it.zoomRatio == 1.0f
                        }?.id
                        val primaryFrontId = availableLenses.firstOrNull {
                            it.facing == CameraLens.FRONT && it.zoomRatio == 1.0f
                        }?.id
                        val mode = when (option.id) {
                            primaryBackId -> CameraLens.BACK
                            primaryFrontId -> CameraLens.FRONT
                            else -> CameraLens.OTHER
                        }
                        persistAndNotify(
                            config.copy(
                                cameraLens = mode,
                                selectedLensId = option.id,
                                selectedCameraId = option.cameraId,
                                selectedZoomRatio = option.zoomRatio,
                                effectiveLensFacing = option.facing,
                            ),
                        )
                    },
                    onMountSelect = { mount ->
                        persistAndNotify(config.copy(mountOrientation = mount))
                    },
                    onResolutionSelect = { res ->
                        persistAndNotify(config.copy(resolution = res))
                    },
                    onBitrateChange = { kbps ->
                        config = config.copy(bitrateKbps = kbps)
                    },
                    onBitrateCommit = {
                        persistAndNotify(config)
                    },
                )

                Button(
                    onClick = {
                        if (telemetry.isStreaming) {
                            stopStreamService()
                        } else {
                            val currentMissing = computeMissingPermissions(context, requiredPermissions)
                            if (currentMissing.isNotEmpty()) {
                                missingPermissions = currentMissing
                                pendingStartAfterPermission = true
                                permissionLauncher.launch(currentMissing.toTypedArray())
                            } else {
                                startStreamService()
                            }
                        }
                    },
                    enabled = telemetry.isStreaming || isConfigValid,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                        .testTag("stream_toggle_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (telemetry.isStreaming) CrimsonAlert else SignalEmerald,
                        contentColor = if (telemetry.isStreaming) TextPrimary else ObsidianBg,
                    ),
                ) {
                    Icon(
                        imageVector = if (telemetry.isStreaming) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (telemetry.isStreaming) "STOP STREAM" else "START STREAM",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun DashboardHeader(
    isStreaming: Boolean,
    viewfinderEnabled: Boolean,
    keepScreenOn: Boolean,
    onToggleViewfinder: () -> Unit,
    onToggleKeepScreenOn: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusDot(active = isStreaming)
                Text(
                    text = "ROVER SENSOR",
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextPrimary,
                )
            }
            Text(
                text = if (isStreaming) "UDP LIVE • H.264 + 50Hz IMU" else "STANDBY • READY FOR MOUNT",
                style = MaterialTheme.typography.labelSmall,
                color = if (isStreaming) SignalEmerald else TextSecondary,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HeaderIconToggle(
                active = viewfinderEnabled,
                icon = if (viewfinderEnabled) Icons.Outlined.Videocam else Icons.Outlined.VideocamOff,
                contentDescription = "Toggle Local Viewfinder",
                activeTint = TelemetryCyan,
                onClick = onToggleViewfinder,
                modifier = Modifier.testTag("viewfinder_toggle"),
            )
            HeaderIconToggle(
                active = keepScreenOn,
                icon = if (keepScreenOn) Icons.Outlined.ScreenLockPortrait else Icons.Outlined.LockOpen,
                contentDescription = "Keep Screen On",
                activeTint = SignalEmerald,
                onClick = onToggleKeepScreenOn,
                modifier = Modifier.testTag("keep_screen_on_toggle"),
            )
        }
    }
}

@Composable
private fun HeaderIconToggle(
    active: Boolean,
    icon: ImageVector,
    contentDescription: String,
    activeTint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (active) activeTint.copy(alpha = 0.16f) else SlateSurface,
        border = BorderStroke(1.dp, if (active) activeTint else SlateOutline),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (active) activeTint else TextSecondary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun PermissionBanner(
    missingCount: Int,
    onGrantClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = AmberContainer),
        border = BorderStroke(1.dp, AmberWarning),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$missingCount permission(s) needed (Camera / GPS / Notif)",
                style = MaterialTheme.typography.bodyMedium,
                color = TextPrimary,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onGrantClick,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("grant_permissions_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AmberWarning,
                    contentColor = ObsidianBg,
                ),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("Grant", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun LocalViewfinderCard(
    config: StreamConfig,
    availableLenses: List<CameraLensOption>,
    isStreaming: Boolean,
    onCameraProviderReady: (ProcessCameraProvider) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isViewAttached by remember { mutableStateOf(false) }

    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
            addOnAttachStateChangeListener(
                object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        isViewAttached = true
                    }

                    override fun onViewDetachedFromWindow(v: View) {
                        isViewAttached = false
                        RoverStateHolder.setPreviewSurfaceProvider(null)
                    }
                },
            )
        }
    }
    var activeProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    val resolvedLens = remember(config, availableLenses) {
        CameraLensCatalog.resolveSelection(config, availableLenses)
    }

    DisposableEffect(
        isViewAttached,
        isStreaming,
        config.cameraLens,
        config.selectedLensId,
        config.selectedCameraId,
        config.selectedZoomRatio,
        config.resolution,
        lifecycleOwner,
    ) {
        if (!isViewAttached) {
            return@DisposableEffect onDispose { }
        }

        var disposed = false
        if (isStreaming) {
            previewView.post {
                if (!disposed && previewView.isAttachedToWindow) {
                    RoverStateHolder.setPreviewSurfaceProvider(previewView.surfaceProvider)
                }
            }
        } else {
            RoverStateHolder.setPreviewSurfaceProvider(null)
            val future = ProcessCameraProvider.getInstance(context)
            val mainExec = ContextCompat.getMainExecutor(context)
            future.addListener(
                {
                    if (disposed || !previewView.isAttachedToWindow) return@addListener
                    try {
                        val provider = future.get()
                        activeProvider = provider
                        onCameraProviderReady(provider)
                        val lenses = CameraLensCatalog.discoverLenses(provider)
                        RoverStateHolder.updateAvailableLenses(lenses)
                        val matched = CameraLensCatalog.resolveSelection(config, lenses)
                        val selector = matched?.toCameraSelector() ?: config.toCameraSelector()
                        val zoomRatio = matched?.zoomRatio ?: config.selectedZoomRatio

                        val resSelector = ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(
                                ResolutionStrategy(
                                    Size(config.resolution.width, config.resolution.height),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                                ),
                            )
                            .build()
                        val preview = Preview.Builder()
                            .setResolutionSelector(resSelector)
                            .build()
                            .apply { setSurfaceProvider(previewView.surfaceProvider) }
                        provider.unbindAll()
                        val cam = provider.bindToLifecycle(lifecycleOwner, selector, preview)
                        if (zoomRatio != 1.0f) {
                            cam.cameraControl.setZoomRatio(zoomRatio)
                        }
                    } catch (e: Exception) {
                        Log.e("LocalViewfinder", "Idle viewfinder bind failed", e)
                        RoverStateHolder.updateTelemetry {
                            it.copy(errorMessage = "Viewfinder error: ${e.message}")
                        }
                    }
                },
                mainExec,
            )
        }

        onDispose {
            disposed = true
            RoverStateHolder.setPreviewSurfaceProvider(null)
            if (!isStreaming) {
                activeProvider?.unbindAll()
            }
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = SlateSurfaceElevated),
        border = BorderStroke(1.dp, TelemetryCyan.copy(alpha = 0.5f)),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "VIEWFINDER • ${(resolvedLens?.label ?: config.effectiveLensFacing.label).uppercase()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TelemetryCyan,
                )
                Text(
                    text = config.resolution.label,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 11.sp,
                    color = TextSecondary,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black),
            ) {
                AndroidView(
                    factory = { previewView },
                    modifier = Modifier.fillMaxSize(),
                )
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val arm = 18.dp.toPx()
                    drawLine(
                        color = SignalEmerald.copy(alpha = 0.75f),
                        start = Offset(cx - arm, cy),
                        end = Offset(cx + arm, cy),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                    drawLine(
                        color = SignalEmerald.copy(alpha = 0.75f),
                        start = Offset(cx, cy - arm),
                        end = Offset(cx, cy + arm),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                }
            }
        }
    }
}

private fun computeMissingPermissions(context: Context, perms: Array<String>): List<String> =
    perms.filter {
        ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
    }
