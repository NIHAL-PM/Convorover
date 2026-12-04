package com.campus.roversensor

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.example.R
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class RoverSensorService : Service(), LifecycleOwner, SensorEventListener {

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var sensorManager: SensorManager
    private lateinit var powerManager: PowerManager
    private lateinit var batteryManager: BatteryManager
    private lateinit var fusedLocationClient: FusedLocationProviderClient

    private var udpSocket: DatagramSocket? = null
    private var targetAddress: InetAddress? = null
    @Volatile
    private var targetPort: Int = 5005
    private val udpSendLock = Any()

    private val videoFrameId = AtomicInteger(0)
    private val telemetryFrameId = AtomicInteger(0)
    private val encodedFrameCounter = AtomicInteger(0)
    private val sentByteCounter = AtomicLong(0L)
    private val sentPacketCounter = AtomicLong(0L)
    private val consecutiveSendErrors = AtomicInteger(0)

    private var mediaCodec: MediaCodec? = null
    private var codecInputSurface: Surface? = null
    private var encoderThread: HandlerThread? = null
    private var encoderHandler: Handler? = null
    @Volatile
    private var cachedSpsPps: ByteArray? = null

    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraExecutor: ExecutorService? = null
    private var telemetryScheduler: ScheduledExecutorService? = null
    private var ioExecutor: ExecutorService? = null

    private val isRunning = AtomicBoolean(false)

    @Volatile
    private var activeConfig = StreamConfig()

    @Volatile
    private var sensorRotationDeg: Int? = null

    @Volatile
    private var latestYawDeg = 0f

    @Volatile
    private var latestRawPitchDeg = 0f

    @Volatile
    private var latestRollDeg = 0f

    @Volatile
    private var latestLat = 0.0

    @Volatile
    private var latestLon = 0.0

    @Volatile
    private var latestAcc = 0f

    @Volatile
    private var latestSpeed = 0f

    @Volatile
    private var hasGpsFix = false

    private var lastStatsMs = System.currentTimeMillis()
    private var lastAttitudeUiMs = 0L

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            latestLat = loc.latitude
            latestLon = loc.longitude
            latestAcc = if (loc.hasAccuracy()) loc.accuracy else 0f
            latestSpeed = if (loc.hasSpeed()) loc.speed else 0f
            hasGpsFix = true
        }
    }

    override fun onCreate() {
        super.onCreate()
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        batteryManager = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        if (action == ACTION_STOP) {
            stopStreamingAndSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to promote foreground service", e)
            RoverStateHolder.updateTelemetry {
                it.copy(isStreaming = false, errorMessage = "Foreground start failed: ${e.message}")
            }
            stopSelf()
            return START_NOT_STICKY
        }

        val newConfig = RoverPrefs.load(this)
        when (action) {
            ACTION_START -> {
                if (!isRunning.get()) {
                    activeConfig = newConfig
                    startStreamingPipeline()
                } else {
                    applyLiveConfigUpdate(newConfig)
                }
            }
            ACTION_UPDATE_CONFIG -> {
                if (isRunning.get()) {
                    applyLiveConfigUpdate(newConfig)
                } else {
                    activeConfig = newConfig
                }
            }
        }

        return START_NOT_STICKY
    }

    private fun startStreamingPipeline() {
        val hostError = ValidationUtil.validateHostOrIp(activeConfig.serverIp)
        if (hostError != null) {
            RoverStateHolder.updateTelemetry {
                it.copy(isStreaming = false, errorMessage = hostError)
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        if (!isRunning.compareAndSet(false, true)) return
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        consecutiveSendErrors.set(0)

        acquireWakeLock()
        RoverStateHolder.onPreviewProviderChanged = {
            if (isRunning.get()) {
                ContextCompat.getMainExecutor(this).execute { bindCameraUseCases() }
            }
        }

        RoverStateHolder.updateTelemetry {
            it.copy(
                isStreaming = true,
                activeMount = activeConfig.mountOrientation,
                activeLens = activeConfig.effectiveLensFacing,
                activeRotDeg = activeConfig.mountOrientation.rotationDegrees(activeConfig.effectiveLensFacing),
                pitchTareDeg = activeConfig.pitchTareDeg,
                errorMessage = null,
            )
        }

        cameraExecutor = Executors.newSingleThreadExecutor()
        ioExecutor = Executors.newSingleThreadExecutor()
        ioExecutor?.execute {
            try {
                val resolvedIp = InetAddress.getByName(activeConfig.serverIp.trim())
                val sock = DatagramSocket().apply {
                    trafficClass = 0x10 // IPTOS_LOWDELAY
                    sendBufferSize = 65536
                }
                targetAddress = resolvedIp
                targetPort = activeConfig.udpPort
                udpSocket = sock

                startSensorsAndLocation()
                setupMediaCodecAndCamera()
                startTelemetryLoop()
            } catch (e: Exception) {
                Log.e(TAG, "Streaming startup error", e)
                RoverStateHolder.updateTelemetry {
                    it.copy(
                        isStreaming = false,
                        errorMessage = e.message ?: "Failed to initialize UDP stream",
                    )
                }
                Handler(Looper.getMainLooper()).post { stopStreamingAndSelf() }
            }
        }
    }

    private fun applyLiveConfigUpdate(newConfig: StreamConfig) {
        val oldConfig = activeConfig
        activeConfig = newConfig
        targetPort = newConfig.udpPort

        val lensChanged = oldConfig.cameraLens != newConfig.cameraLens ||
            oldConfig.selectedLensId != newConfig.selectedLensId ||
            oldConfig.selectedCameraId != newConfig.selectedCameraId ||
            oldConfig.selectedZoomRatio != newConfig.selectedZoomRatio
        val resolutionChanged = oldConfig.resolution != newConfig.resolution
        val bitrateChanged = oldConfig.bitrateKbps != newConfig.bitrateKbps
        val ipChanged = oldConfig.serverIp.trim() != newConfig.serverIp.trim()

        if (ipChanged) {
            val hostError = ValidationUtil.validateHostOrIp(newConfig.serverIp)
            if (hostError != null) {
                RoverStateHolder.updateTelemetry { it.copy(errorMessage = hostError) }
            } else {
                ioExecutor?.execute {
                    try {
                        targetAddress = InetAddress.getByName(newConfig.serverIp.trim())
                        consecutiveSendErrors.set(0)
                        RoverStateHolder.updateTelemetry { it.copy(errorMessage = null) }
                    } catch (e: Exception) {
                        RoverStateHolder.updateTelemetry {
                            it.copy(errorMessage = "Invalid IP: ${e.message}")
                        }
                    }
                }
            }
        }

        if (resolutionChanged) {
            ContextCompat.getMainExecutor(this).execute {
                teardownEncoderAndCamera()
                setupMediaCodecAndCamera()
            }
        } else {
            if (bitrateChanged) {
                try {
                    mediaCodec?.setParameters(
                        Bundle().apply {
                            putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, newConfig.bitrateKbps * 1000)
                        },
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Dynamic bitrate update failed, recreating encoder", e)
                    ContextCompat.getMainExecutor(this).execute {
                        teardownEncoderAndCamera()
                        setupMediaCodecAndCamera()
                    }
                }
            }
            if (lensChanged) {
                sensorRotationDeg = null
                ContextCompat.getMainExecutor(this).execute { bindCameraUseCases() }
            }
        }

        RoverStateHolder.updateTelemetry {
            it.copy(
                activeMount = newConfig.mountOrientation,
                activeLens = newConfig.effectiveLensFacing,
                activeRotDeg = newConfig.mountOrientation.rotationDegrees(
                    newConfig.effectiveLensFacing,
                    if (lensChanged) null else sensorRotationDeg,
                ),
                pitchTareDeg = newConfig.pitchTareDeg,
            )
        }
    }

    private fun acquireWakeLock() {
        val wl = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "RoverSensor::StreamWakeLock",
        )
        wl.setReferenceCounted(false)
        wl.acquire(12 * 60 * 60 * 1000L)
        wakeLock = wl
    }

    private fun startSensorsAndLocation() {
        Handler(Looper.getMainLooper()).post {
            val rotSensor = ImuMath.selectBestRotationSensor(sensorManager)
            if (rotSensor != null) {
                sensorManager.registerListener(this, rotSensor, SensorManager.SENSOR_DELAY_GAME)
            } else {
                RoverStateHolder.updateTelemetry {
                    it.copy(errorMessage = "No rotation vector IMU sensor available on device")
                }
            }

            val hasFine = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            val hasCoarse = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED

            if (hasFine || hasCoarse) {
                try {
                    fusedLocationClient.lastLocation.addOnSuccessListener { lastLoc ->
                        if (lastLoc != null && !hasGpsFix) {
                            latestLat = lastLoc.latitude
                            latestLon = lastLoc.longitude
                            latestAcc = if (lastLoc.hasAccuracy()) lastLoc.accuracy else 0f
                            latestSpeed = if (lastLoc.hasSpeed()) lastLoc.speed else 0f
                            hasGpsFix = true
                        }
                    }

                    val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 500L)
                        .setMinUpdateIntervalMillis(250L)
                        .build()
                    fusedLocationClient.requestLocationUpdates(
                        request,
                        locationCallback,
                        Looper.getMainLooper(),
                    )
                } catch (se: SecurityException) {
                    Log.w(TAG, "Location permission missing at runtime", se)
                }
            }
        }
    }

    private fun setupMediaCodecAndCamera() {
        val cfg = activeConfig
        val thread = HandlerThread("RoverH264Encoder", Process.THREAD_PRIORITY_URGENT_AUDIO).apply {
            start()
        }
        encoderThread = thread
        val handler = Handler(thread.looper)
        encoderHandler = handler
        cachedSpsPps = null

        val codec = MediaCodec.createEncoderByType(VIDEO_MIME)
        codec.setCallback(
            object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

                override fun onOutputBufferAvailable(
                    codec: MediaCodec,
                    index: Int,
                    info: MediaCodec.BufferInfo,
                ) {
                    if (!isRunning.get()) {
                        try {
                            codec.releaseOutputBuffer(index, false)
                        } catch (e: Exception) {
                            Log.d(TAG, "Release buffer skipped during stop: ${e.message}")
                        }
                        return
                    }

                    val buffer = try {
                        codec.getOutputBuffer(index)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to read encoder output buffer", e)
                        null
                    }

                    if (buffer == null || info.size <= 0) {
                        try {
                            codec.releaseOutputBuffer(index, false)
                        } catch (e: Exception) {
                            Log.d(TAG, "Release empty buffer failed: ${e.message}")
                        }
                        return
                    }

                    val payload = ByteArray(info.size)
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    buffer.get(payload)

                    try {
                        codec.releaseOutputBuffer(index, false)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed releasing output buffer", e)
                    }

                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isKeyFrame = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0

                    if (isConfig) {
                        cachedSpsPps = payload
                        return
                    }

                    val frameBytes = if (isKeyFrame) {
                        val spsPps = cachedSpsPps
                        if (spsPps != null && !startsWithBytes(payload, spsPps)) {
                            ByteArray(spsPps.size + payload.size).also { combined ->
                                System.arraycopy(spsPps, 0, combined, 0, spsPps.size)
                                System.arraycopy(payload, 0, combined, spsPps.size, payload.size)
                            }
                        } else {
                            payload
                        }
                    } else {
                        payload
                    }

                    val fid = videoFrameId.getAndIncrement() and 0xFFFF
                    sendUdpFrame(PACKET_VIDEO_H264, fid, frameBytes)
                    encodedFrameCounter.incrementAndGet()
                }

                override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                    Log.e(TAG, "MediaCodec error", e)
                    RoverStateHolder.updateTelemetry {
                        it.copy(errorMessage = "Encoder error: ${e.message}")
                    }
                }

                override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                    val csd0 = format.getByteBuffer("csd-0")
                    val csd1 = format.getByteBuffer("csd-1")
                    if (csd0 != null) {
                        val b0 = ByteArray(csd0.remaining()).also { csd0.duplicate().get(it) }
                        val b1 = if (csd1 != null) {
                            ByteArray(csd1.remaining()).also { csd1.duplicate().get(it) }
                        } else {
                            ByteArray(0)
                        }
                        cachedSpsPps = b0 + b1
                    }
                }
            },
            handler,
        )

        configureMediaCodecWithFallback(codec, cfg.resolution.width, cfg.resolution.height, cfg.bitrateKbps)
        val inputSurface = codec.createInputSurface()
        codec.start()

        mediaCodec = codec
        codecInputSurface = inputSurface

        ContextCompat.getMainExecutor(this).execute {
            val providerFuture = ProcessCameraProvider.getInstance(this)
            providerFuture.addListener(
                {
                    if (!isRunning.get()) return@addListener
                    try {
                        cameraProvider = providerFuture.get()
                        bindCameraUseCases()
                    } catch (e: Exception) {
                        Log.e(TAG, "CameraProvider error", e)
                        RoverStateHolder.updateTelemetry {
                            it.copy(errorMessage = "Camera init failed: ${e.message}")
                        }
                    }
                },
                ContextCompat.getMainExecutor(this),
            )
        }
    }

    private fun configureMediaCodecWithFallback(
        codec: MediaCodec,
        width: Int,
        height: Int,
        bitrateKbps: Int,
    ) {
        val strictFormat = buildBaseVideoFormat(width, height, bitrateKbps).apply {
            setInteger(
                MediaFormat.KEY_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedBaseline,
            )
            setInteger(
                MediaFormat.KEY_LEVEL,
                MediaCodecInfo.CodecProfileLevel.AVCLevel3,
            )
            setInteger(MediaFormat.KEY_LATENCY, 0)
            setInteger(
                MediaFormat.KEY_BITRATE_MODE,
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR,
            )
        }
        try {
            codec.configure(strictFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            return
        } catch (e: Exception) {
            Log.w(TAG, "Strict ConstrainedBaseline config rejected, retrying compatible low-latency format", e)
        }

        val fallbackFormat = buildBaseVideoFormat(width, height, bitrateKbps).apply {
            setInteger(MediaFormat.KEY_LATENCY, 0)
            setInteger(
                MediaFormat.KEY_BITRATE_MODE,
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR,
            )
        }
        try {
            codec.configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            Log.w(TAG, "Fallback encoder flags rejected, using base video format", e)
            val minimalFormat = buildBaseVideoFormat(width, height, bitrateKbps)
            codec.configure(minimalFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
    }

    private fun buildBaseVideoFormat(width: Int, height: Int, bitrateKbps: Int): MediaFormat =
        MediaFormat.createVideoFormat(VIDEO_MIME, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateKbps * 1000)
            setInteger(MediaFormat.KEY_FRAME_RATE, TARGET_FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

    private fun resolveTargetFpsRange(cfg: StreamConfig): Range<Int>? {
        return try {
            val camMgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val explicitId = if (cfg.cameraLens == CameraLens.OTHER) cfg.selectedCameraId else null
            val desiredFacing = if (cfg.effectiveLensFacing == CameraLens.FRONT) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
            val candidateIds = if (!explicitId.isNullOrEmpty()) {
                listOf(explicitId)
            } else {
                camMgr.cameraIdList.toList()
            }
            for (id in candidateIds) {
                val chars = camMgr.getCameraCharacteristics(id)
                if (explicitId == null && chars.get(CameraCharacteristics.LENS_FACING) != desiredFacing) {
                    continue
                }
                val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                    ?: continue
                val exact = ranges.firstOrNull { it.lower == TARGET_FPS && it.upper == TARGET_FPS }
                if (exact != null) return exact
                val capped = ranges
                    .filter { it.upper == TARGET_FPS }
                    .maxByOrNull { it.lower }
                if (capped != null) return capped
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query supported AE FPS ranges", e)
            null
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        val surface = codecInputSurface ?: return
        val executor = cameraExecutor ?: return
        if (!isRunning.get() || !surface.isValid) return

        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera) {
            RoverStateHolder.updateTelemetry { it.copy(errorMessage = "Camera permission not granted") }
            return
        }

        val catalog = CameraLensCatalog.discoverLenses(provider)
        RoverStateHolder.updateAvailableLenses(catalog)

        val cfg = activeConfig
        val resolvedOption = CameraLensCatalog.resolveSelection(cfg, catalog)
        val selector = resolvedOption?.toCameraSelector() ?: cfg.toCameraSelector()
        val effectiveFacing = resolvedOption?.facing ?: cfg.effectiveLensFacing
        val zoomRatio = resolvedOption?.zoomRatio ?: cfg.selectedZoomRatio

        val resSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(cfg.resolution.width, cfg.resolution.height),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                ),
            )
            .build()

        val encoderBuilder = Preview.Builder()
            .setResolutionSelector(resSelector)

        resolveTargetFpsRange(cfg)?.let { fpsRange ->
            Camera2Interop.Extender(encoderBuilder).setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                fpsRange,
            )
        }

        val encoderPreview = encoderBuilder.build()

        encoderPreview.setSurfaceProvider(executor) { request ->
            if (isRunning.get() && surface.isValid) {
                request.provideSurface(surface, executor) { }
            } else {
                request.willNotProvideSurface()
            }
        }

        val localProvider = RoverStateHolder.localSurfaceProvider
        try {
            provider.unbindAll()
            val camera = if (localProvider != null) {
                val localPreview = Preview.Builder()
                    .build()
                    .apply { setSurfaceProvider(localProvider) }
                try {
                    provider.bindToLifecycle(this, selector, encoderPreview, localPreview)
                } catch (dualEx: Exception) {
                    Log.w(TAG, "Dual preview unsupported on this lens, falling back to encoder-only", dualEx)
                    provider.unbindAll()
                    RoverStateHolder.updateTelemetry {
                        it.copy(errorMessage = "Viewfinder unavailable while streaming on this lens")
                    }
                    provider.bindToLifecycle(this, selector, encoderPreview)
                }
            } else {
                provider.bindToLifecycle(this, selector, encoderPreview)
            }

            if (zoomRatio != 1.0f) {
                camera.cameraControl.setZoomRatio(zoomRatio)
            }

            val sensorDeg = camera.cameraInfo.sensorRotationDegrees
            sensorRotationDeg = sensorDeg
            RoverStateHolder.updateTelemetry {
                it.copy(
                    activeLens = effectiveFacing,
                    activeLensLabel = resolvedOption?.label ?: effectiveFacing.label,
                    activeRotDeg = cfg.mountOrientation.rotationDegrees(effectiveFacing, sensorDeg),
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "CameraX bind failed", e)
            RoverStateHolder.updateTelemetry {
                it.copy(errorMessage = "Camera bind failed: ${e.message}")
            }
        }
    }

    private fun startTelemetryLoop() {
        lastStatsMs = System.currentTimeMillis()
        encodedFrameCounter.set(0)
        sentByteCounter.set(0L)

        val scheduler = Executors.newSingleThreadScheduledExecutor()
        telemetryScheduler = scheduler
        scheduler.scheduleAtFixedRate(
            {
                if (!isRunning.get()) return@scheduleAtFixedRate
                try {
                    transmitTelemetryPacket()
                    updateDashboardMetrics()
                } catch (e: Exception) {
                    Log.w(TAG, "Telemetry tick error", e)
                }
            },
            0L,
            TELEMETRY_PERIOD_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun transmitTelemetryPacket() {
        val cfg = activeConfig
        val yaw = latestYawDeg
        val rawPitch = latestRawPitchDeg
        val relPitch = ImuMath.round1(rawPitch - cfg.pitchTareDeg)
        val roll = latestRollDeg
        val bat = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            .coerceIn(0, 100)
        val therm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            powerManager.currentThermalStatus
        } else {
            0
        }
        val effectiveFacing = cfg.effectiveLensFacing
        val rot = cfg.mountOrientation.rotationDegrees(effectiveFacing, sensorRotationDeg)
        val ts = System.currentTimeMillis()

        val json = String.format(
            Locale.US,
            "{\"lat\":%.7f,\"lon\":%.7f,\"acc\":%.2f,\"speed\":%.2f," +
                "\"yaw\":%.1f,\"pitch\":%.1f,\"roll\":%.1f," +
                "\"bat\":%d,\"therm\":%d," +
                "\"mount\":\"%s\",\"lens\":\"%s\",\"rot\":%d,\"ts\":%d}",
            latestLat,
            latestLon,
            latestAcc,
            latestSpeed,
            yaw,
            relPitch,
            roll,
            bat,
            therm,
            cfg.mountOrientation.wireValue,
            effectiveFacing.wireValue,
            rot,
            ts,
        )

        val payload = json.toByteArray(Charsets.UTF_8)
        val fid = telemetryFrameId.getAndIncrement() and 0xFFFF
        sendUdpFrame(PACKET_JSON_TELEMETRY, fid, payload)
    }

    private fun updateDashboardMetrics() {
        val now = System.currentTimeMillis()
        val elapsedStatsMs = now - lastStatsMs
        val shouldUpdateStats = elapsedStatsMs >= 500L
        if (!shouldUpdateStats && now - lastAttitudeUiMs < 50L) return
        lastAttitudeUiMs = now

        val cfg = activeConfig
        val relPitch = ImuMath.round1(latestRawPitchDeg - cfg.pitchTareDeg)
        val bat = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            .coerceIn(0, 100)
        val therm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            powerManager.currentThermalStatus
        } else {
            0
        }

        if (shouldUpdateStats) {
            val frames = encodedFrameCounter.getAndSet(0)
            val bytes = sentByteCounter.getAndSet(0L)
            lastStatsMs = now
            val fps = frames * 1000f / elapsedStatsMs.toFloat()
            val kbps = (bytes * 8f) / elapsedStatsMs.toFloat()

            RoverStateHolder.updateTelemetry {
                it.copy(
                    isStreaming = true,
                    videoFps = ImuMath.round1(fps),
                    bandwidthKbps = ImuMath.round1(kbps),
                    yawDeg = latestYawDeg,
                    rawPitchDeg = latestRawPitchDeg,
                    pitchDeg = relPitch,
                    rollDeg = latestRollDeg,
                    lat = latestLat,
                    lon = latestLon,
                    gpsAccuracyM = latestAcc,
                    speedMps = latestSpeed,
                    hasGpsFix = hasGpsFix,
                    batteryPct = bat,
                    thermalStatus = therm,
                    activeMount = cfg.mountOrientation,
                    activeLens = cfg.effectiveLensFacing,
                    activeRotDeg = cfg.mountOrientation.rotationDegrees(cfg.effectiveLensFacing, sensorRotationDeg),
                    pitchTareDeg = cfg.pitchTareDeg,
                    packetsSent = sentPacketCounter.get(),
                )
            }
        } else {
            RoverStateHolder.updateTelemetry {
                it.copy(
                    yawDeg = latestYawDeg,
                    rawPitchDeg = latestRawPitchDeg,
                    pitchDeg = relPitch,
                    rollDeg = latestRollDeg,
                    lat = latestLat,
                    lon = latestLon,
                    gpsAccuracyM = latestAcc,
                    speedMps = latestSpeed,
                    hasGpsFix = hasGpsFix,
                    batteryPct = bat,
                    thermalStatus = therm,
                )
            }
        }
    }

    private fun sendUdpFrame(packetType: Byte, frameId: Int, payload: ByteArray) {
        val sock = udpSocket ?: return
        val addr = targetAddress ?: return
        val port = targetPort

        val totalChunks = ((payload.size + MAX_PAYLOAD_BYTES - 1) / MAX_PAYLOAD_BYTES).coerceAtLeast(1)
        if (totalChunks > 255) {
            Log.w(TAG, "Dropping oversized frame (${payload.size} B, $totalChunks chunks)")
            return
        }

        synchronized(udpSendLock) {
            var offset = 0
            for (chunkIdx in 0 until totalChunks) {
                val chunkLen = minOf(MAX_PAYLOAD_BYTES, payload.size - offset)
                val datagram = ByteArray(HEADER_BYTES + chunkLen)
                datagram[0] = packetType
                datagram[1] = ((frameId ushr 8) and 0xFF).toByte()
                datagram[2] = (frameId and 0xFF).toByte()
                datagram[3] = (chunkIdx and 0xFF).toByte()
                datagram[4] = (totalChunks and 0xFF).toByte()
                datagram[5] = 0x00
                datagram[6] = 0x00
                datagram[7] = 0x00
                if (chunkLen > 0) {
                    System.arraycopy(payload, offset, datagram, HEADER_BYTES, chunkLen)
                }
                try {
                    sock.send(DatagramPacket(datagram, datagram.size, addr, port))
                    sentByteCounter.addAndGet(datagram.size.toLong())
                    sentPacketCounter.incrementAndGet()
                    if (consecutiveSendErrors.getAndSet(0) >= UDP_ERROR_THRESHOLD) {
                        RoverStateHolder.updateTelemetry { it.copy(errorMessage = null) }
                    }
                } catch (e: Exception) {
                    val count = consecutiveSendErrors.incrementAndGet()
                    if (count == UDP_ERROR_THRESHOLD || count % 100 == 0) {
                        Log.w(TAG, "UDP send failed ($count consecutive)", e)
                        RoverStateHolder.updateTelemetry {
                            it.copy(errorMessage = "UDP send error: ${e.message ?: "Network unreachable"}")
                        }
                    }
                    break
                }
                offset += chunkLen
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR &&
            event.sensor.type != Sensor.TYPE_GAME_ROTATION_VECTOR
        ) {
            return
        }
        val angles = ImuMath.computeAngles(event.values, activeConfig.mountOrientation)
        latestYawDeg = angles.yawDeg
        latestRawPitchDeg = angles.rawPitchDeg
        latestRollDeg = angles.rollDeg
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun teardownEncoderAndCamera() {
        try {
            cameraProvider?.unbindAll()
        } catch (e: Exception) {
            Log.w(TAG, "Camera unbind error", e)
        }
        try {
            mediaCodec?.signalEndOfInputStream()
        } catch (_: Exception) {
        }
        try {
            mediaCodec?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "MediaCodec stop error", e)
        }
        try {
            mediaCodec?.release()
        } catch (e: Exception) {
            Log.w(TAG, "MediaCodec release error", e)
        }
        mediaCodec = null
        try {
            codecInputSurface?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Surface release error", e)
        }
        codecInputSurface = null
        encoderThread?.quitSafely()
        encoderThread = null
        encoderHandler = null
        cachedSpsPps = null
    }

    private fun stopStreamingAndSelf() {
        isRunning.set(false)
        RoverStateHolder.onPreviewProviderChanged = null

        telemetryScheduler?.shutdownNow()
        telemetryScheduler = null

        sensorManager.unregisterListener(this)
        try {
            fusedLocationClient.removeLocationUpdates(locationCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Location remove updates error", e)
        }

        Handler(Looper.getMainLooper()).post {
            teardownEncoderAndCamera()
            cameraExecutor?.shutdownNow()
            cameraExecutor = null
        }

        try {
            udpSocket?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Socket close error", e)
        }
        udpSocket = null

        ioExecutor?.shutdownNow()
        ioExecutor = null

        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock release error", e)
        }
        wakeLock = null

        RoverStateHolder.updateTelemetry {
            it.copy(isStreaming = false, videoFps = 0f, bandwidthKbps = 0f)
        }

        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        isRunning.set(false)
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        RoverStateHolder.onPreviewProviderChanged = null
        telemetryScheduler?.shutdownNow()
        sensorManager.unregisterListener(this)
        try {
            fusedLocationClient.removeLocationUpdates(locationCallback)
        } catch (_: Exception) {
        }
        teardownEncoderAndCamera()
        cameraExecutor?.shutdownNow()
        ioExecutor?.shutdownNow()
        try {
            udpSocket?.close()
        } catch (_: Exception) {
        }
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        RoverStateHolder.updateTelemetry {
            it.copy(isStreaming = false, videoFps = 0f, bandwidthKbps = 0f)
        }
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notif_channel_desc)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val stopIntent = Intent(this, RoverSensorService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val cfg = RoverPrefs.load(this)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText("UDP -> ${cfg.serverIp}:${cfg.udpPort} (${cfg.resolution.label})")
            .setContentIntent(openPending)
            .addAction(0, getString(R.string.notif_stop_action), stopPending)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun startsWithBytes(data: ByteArray, prefix: ByteArray): Boolean {
        if (data.size < prefix.size) return false
        for (i in prefix.indices) {
            if (data[i] != prefix[i]) return false
        }
        return true
    }

    companion object {
        private const val TAG = "RoverSensorService"
        private const val CHANNEL_ID = "rover_sensor_stream_channel"
        private const val NOTIFICATION_ID = 101

        private const val VIDEO_MIME = "video/avc"
        private const val TARGET_FPS = 20
        private const val TELEMETRY_PERIOD_MS = 20L
        private const val UDP_ERROR_THRESHOLD = 10

        private const val PACKET_VIDEO_H264: Byte = 0x01
        private const val PACKET_JSON_TELEMETRY: Byte = 0x02
        private const val HEADER_BYTES = 8
        private const val MAX_DATAGRAM_BYTES = 1200
        private const val MAX_PAYLOAD_BYTES = MAX_DATAGRAM_BYTES - HEADER_BYTES

        const val ACTION_START = "com.campus.roversensor.ACTION_START"
        const val ACTION_STOP = "com.campus.roversensor.ACTION_STOP"
        const val ACTION_UPDATE_CONFIG = "com.campus.roversensor.ACTION_UPDATE_CONFIG"
    }
}
