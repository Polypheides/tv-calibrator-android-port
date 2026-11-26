package com.slidebean.tvcalibrator.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import com.slidebean.calibrationkit.CameraProfile
import com.slidebean.calibrationkit.CameraSettings
import com.slidebean.calibrationkit.ColourMath
import com.slidebean.calibrationkit.Mat3
import com.slidebean.calibrationkit.ProfileStats
import com.slidebean.calibrationkit.clamp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class RawStats(
    val mean: DoubleArray,
    val clipped: Boolean,
    val uneven: Double,
    val maxRaw: Double,
    val plateau: Boolean
)

data class CameraReading(
    val rgb: DoubleArray,
    val duration: Double,
    val uneven: Double,
    val peak: Double,
    val settings: CameraSettings,
    val capturedAt: Double
)

data class DarkLevel(
    val short: DoubleArray,
    val long: DoubleArray,
    val tShort: Double = T_SHORT,
    val tLong: Double = T_LONG
) {
    fun at(t: Double): DoubleArray {
        val span = tLong - tShort
        val f = if (span > 1e-6) (t - tShort) / span else 0.0
        return DoubleArray(3) { i -> short[i] + (long[i] - short[i]) * f }
    }

    companion object {
        const val T_SHORT = 1.0 / 30.0
        const val T_LONG = 0.25
    }
}

object RawAnalysis {
    const val DEFAULT_FULL_SCALE = 16383.0

    fun measure(image: Image, cfaPattern: Int, white: Double, floor: Double): RawStats? {
        if (image.format != ImageFormat.RAW_SENSOR) return null
        val cell = when (cfaPattern) {
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB -> intArrayOf(0, 1, 1, 2)
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> intArrayOf(1, 0, 2, 1)
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> intArrayOf(1, 2, 0, 1)
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> intArrayOf(2, 1, 1, 0)
            else -> return null
        }
        val plane = image.planes[0]
        val buf = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride // normally 2 bytes for RAW_SENSOR

        val boxW = (width / 10) and 1.inv()
        val boxH = (height / 10) and 1.inv()
        val x0 = (width / 2 - boxW / 2) and 1.inv()
        val y0 = (height / 2 - boxH / 2) and 1.inv()
        if (boxW <= 0 || boxH <= 0) return null

        val sum = DoubleArray(3)
        val count = DoubleArray(3)
        val quarter = DoubleArray(4)
        val quarterN = DoubleArray(4)
        var clipped = false
        val safeWhite = clamp(white, 255.0, 65535.0)
        val clipLevel = (safeWhite * 0.98).toInt()
        var maxRaw = 0
        val histogram = IntArray(65536)

        for (y in y0 until (y0 + boxH)) {
            val rowBase = y * rowStride
            val qy = if (y < y0 + boxH / 2) 0 else 2
            val parity = (y and 1) * 2
            for (x in x0 until (x0 + boxW)) {
                val raw = buf.getShort(rowBase + x * pixelStride).toInt() and 0xFFFF
                if (raw >= clipLevel) clipped = true
                if (raw > maxRaw) maxRaw = raw
                histogram[raw]++
                val v = raw.toDouble()
                val c = cell[parity + (x and 1)]
                sum[c] += v
                count[c] += 1.0
                val q = qy + (if (x < x0 + boxW / 2) 0 else 1)
                quarter[q] += v
                quarterN[q] += 1.0
            }
        }

        val mean = DoubleArray(3) { i -> if (count[i] > 0.0) sum[i] / count[i] else 0.0 }
        val qMeans = DoubleArray(4) { i -> if (quarterN[i] > 0.0) quarter[i] / quarterN[i] else 0.0 }
        val qAvg = qMeans.sum() / 4.0
        val uneven = if (qAvg > 0.0) ((qMeans.maxOrNull() ?: 0.0) - (qMeans.minOrNull() ?: 0.0)) / qAvg else 0.0

        val band = max(2, maxRaw * 3 / 1000)
        var nearTop = 0
        for (k in max(0, maxRaw - band)..maxRaw) {
            nearTop += histogram[k]
        }
        val total = boxW * boxH
        val plateau = maxRaw.toDouble() > max(safeWhite * 0.12, floor * 2.0) &&
            total > 0 &&
            nearTop.toDouble() / total.toDouble() > 0.01
        if (plateau) clipped = true

        return RawStats(
            mean = mean,
            clipped = clipped,
            uneven = uneven,
            maxRaw = maxRaw.toDouble(),
            plateau = plateau
        )
    }
}

class CameraMeter(private val context: Context) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val mutex = Mutex()
    private val cameraScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null

    var cameraId: String = ""
        private set
    var rawSize: Size = Size(4000, 3000)
        private set
    var iso: Int = 50
        private set
    var minDuration: Double = 1.0 / 8000.0
        private set
    var maxDuration: Double = 0.25
        private set
    var minFocusDistance: Float = 0.0f
        private set
    var cfaPattern: Int = CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB
        private set
    var whiteLevel: Double = RawAnalysis.DEFAULT_FULL_SCALE
        private set
    var floorLevel: Double = 0.0
        private set
    var focalLengthMm: Float = 0.0f
        private set

    private var duration: Double = 1.0 / 250.0
    private var pendingCapture: ((RawStats?) -> Unit)? = null
    private var pendingLearnsWhite: Boolean = true

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow("The camera is off.")
    val message: StateFlow<String> = _message.asStateFlow()

    private val _dark = MutableStateFlow<DarkLevel?>(null)
    val dark: StateFlow<DarkLevel?> = _dark.asStateFlow()

    private val _lastReading = MutableStateFlow<CameraReading?>(null)
    val lastReading: StateFlow<CameraReading?> = _lastReading.asStateFlow()

    private val _logLines = MutableStateFlow<List<String>>(emptyList())
    val logLines: StateFlow<List<String>> = _logLines.asStateFlow()

    val ready: Boolean get() = _running.value && _dark.value != null

    val settings: CameraSettings
        get() = CameraSettings(
            iso = iso.toDouble(),
            format = "${rawSize.width}x${rawSize.height} ${cfaName(cfaPattern)}",
            lens = "Back ${String.format(Locale.US, "%.2f", focalLengthMm)}mm (id=$cameraId)",
            aperture = null
        )

    private fun cfaName(cfa: Int): String = when (cfa) {
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB -> "rggb"
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> "grbg"
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> "gbrg"
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> "bggr"
        else -> "raw$cfa"
    }

    fun log(line: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val next = (_logLines.value + "$stamp  $line").takeLast(200)
        _logLines.value = next
    }

    /**
     * Selects the main back wide camera on SM-S908B (6.40 mm, 4000x3000 RAW_SENSOR)
     * rather than the 2.20 mm ultrawide.
     */
    private fun selectMainBackRawCamera(): String? {
        data class Candidate(val id: String, val focal: Float, val area: Int)
        val candidates = mutableListOf<Candidate>()
        for (id in cameraManager.cameraIdList) {
            val ch = cameraManager.getCameraCharacteristics(id)
            if (ch.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
            val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: continue
            val hasRaw = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
            val hasManual = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
            if (!hasRaw || !hasManual) continue
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: continue
            val sizes = map.getOutputSizes(ImageFormat.RAW_SENSOR) ?: continue
            if (sizes.isEmpty()) continue
            val maxSize = sizes.maxByOrNull { it.width * it.height } ?: continue
            val focal = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
            candidates.add(Candidate(id, focal, maxSize.width * maxSize.height))
        }
        if (candidates.isEmpty()) return null
        // Prefer main wide (~6.40 mm on S22 Ultra) over ultrawide (~2.20 mm)
        return candidates.minByOrNull { abs(it.focal - 6.40f) }?.id
    }

    fun buildApproximateProfile(): CameraProfile? {
        if (cameraId.isEmpty()) return null
        val ch = cameraManager.getCameraCharacteristics(cameraId)
        val ct1 = ch.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1) ?: return null
        val mat = List(3) { r ->
            List(3) { c -> ct1.getElement(c, r).toDouble() }
        }
        val inv: Mat3 = try {
            ColourMath.inverse(mat)
        } catch (_: Exception) {
            return null
        }
        // Normalize scale so D65-ish response is in realistic cd/m^2 range (approximate without colorimeter)
        val scaled = inv.map { row -> row.map { it * 0.05 } }
        return CameraProfile(
            model = Build.MODEL ?: "SM-S908B",
            name = "${Build.MANUFACTURER} ${Build.MODEL} (D65 fallback)",
            version = 1,
            matrix = scaled,
            camera = settings,
            stats = ProfileStats(deAvg = null, unseen = null, tvs = emptyList())
        )
    }

    @SuppressLint("MissingPermission")
    suspend fun start(surface: Surface? = null): String? {
        if (_running.value) return null
        previewSurface = surface
        _message.value = "Starting the camera…"

        val t = HandlerThread("tvcal.camera").apply { start() }
        val h = Handler(t.looper)
        thread = t
        handler = h

        val id = selectMainBackRawCamera() ?: run {
            _message.value = "No back camera with RAW + manual sensor support found."
            return _message.value
        }
        cameraId = id
        val ch = cameraManager.getCameraCharacteristics(id)
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        rawSize = map.getOutputSizes(ImageFormat.RAW_SENSOR).maxByOrNull { it.width * it.height }!!
        cfaPattern = ch.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
            ?: CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB
        whiteLevel = (ch.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 16383).toDouble()
        iso = ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.lower ?: 50
        val expRange = ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        minDuration = max((expRange?.lower ?: 125_000L) / 1e9, 1.0 / 8000.0)
        maxDuration = min((expRange?.upper ?: 250_000_000L) / 1e9, 0.25)
        minFocusDistance = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 10.0f
        focalLengthMm = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f

        log("Selected camera id=$id (${String.format(Locale.US, "%.2f", focalLengthMm)}mm), RAW ${rawSize.width}x${rawSize.height} ${cfaName(cfaPattern)}")
        log("Locked ISO=$iso, whiteLevel=${whiteLevel.toInt()}, minFocusDist=$minFocusDistance, exp=${minDuration}..${maxDuration}s")

        val reader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            val stats = try {
                RawAnalysis.measure(img, cfaPattern, whiteLevel, floorLevel)
            } finally {
                img.close()
            }
            if (pendingLearnsWhite && stats != null && stats.plateau && stats.maxRaw < whiteLevel * 0.98) {
                whiteLevel = stats.maxRaw
                log("Sensor white level ${stats.maxRaw.toInt()} (learned from clipped photo)")
            }
            val cb = pendingCapture
            pendingCapture = null
            cb?.invoke(stats)
        }, h)

        val devErr = suspendCancellableCoroutine<String?> { cont ->
            cameraManager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    if (cont.isActive) cont.resume(null)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                    if (cont.isActive) cont.resume("Camera disconnected.")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    if (cont.isActive) cont.resume("Camera error $error")
                }
            }, h)
        }
        if (devErr != null) {
            _message.value = devErr
            return devErr
        }

        val dev = cameraDevice ?: return "Camera failed to open."
        val targets = buildList {
            previewSurface?.let { add(it) }
            add(reader.surface)
        }
        val sessErr = configureSession(targets)
        if (sessErr != null) {
            _message.value = sessErr
            return sessErr
        }

        startPreviewRepeating()

        _running.value = true
        _message.value = if (_dark.value == null) {
            "Cover the lens and measure the darkness once."
        } else {
            "Ready to measure."
        }
        return null
    }

    private suspend fun configureSession(targets: List<Surface>): String? {
        val dev = cameraDevice ?: return "Camera not open."
        val h = handler ?: return "Handler not ready."
        captureSession?.close()
        captureSession = null
        return suspendCancellableCoroutine { cont ->
            val outputs = targets.map { OutputConfiguration(it) }
            val cfg = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                { runnable -> h.post(runnable) },
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (cont.isActive) cont.resume("Camera session configuration failed.")
                    }
                }
            )
            dev.createCaptureSession(cfg)
        }
    }

    private fun startPreviewRepeating() {
        val dev = cameraDevice ?: return
        val sess = captureSession ?: return
        val h = handler ?: return
        val surf = previewSurface ?: return
        if (!surf.isValid) return
        val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(surf)
            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            set(CaptureRequest.LENS_FOCUS_DISTANCE, minFocusDistance)
        }.build()
        sess.setRepeatingRequest(req, null, h)
    }

    fun onPreviewSurfaceAvailable(surface: Surface) {
        cameraScope.launch { attachPreview(surface) }
    }

    fun onPreviewSurfaceDestroyed() {
        cameraScope.launch { detachPreview() }
    }

    suspend fun attachPreview(surface: Surface) {
        previewSurface = surface
        if (!_running.value) return
        val readerSurf = imageReader?.surface ?: return
        mutex.withLock {
            if (configureSession(listOf(surface, readerSurf)) == null) {
                startPreviewRepeating()
            }
        }
    }

    suspend fun detachPreview() {
        previewSurface = null
        if (!_running.value) return
        val readerSurf = imageReader?.surface ?: return
        mutex.withLock {
            try {
                captureSession?.stopRepeating()
            } catch (_: Exception) {
            }
            configureSession(listOf(readerSurf))
        }
    }

    private fun applyManualControls(builder: CaptureRequest.Builder, exposureSec: Double) {
        val expNs = clamp((exposureSec * 1e9).toLong(), (minDuration * 1e9).toLong(), (maxDuration * 1e9).toLong())
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_OFF)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
        builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, minFocusDistance)
        builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
        builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs)
        builder.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_OFF)
    }

    fun stop() {
        captureSession?.close()
        captureSession = null
        cameraDevice?.close()
        cameraDevice = null
        imageReader?.close()
        imageReader = null
        thread?.quitSafely()
        thread = null
        handler = null
        _running.value = false
        _message.value = "The camera is off."
    }

    private suspend fun shot(seconds: Double, isDark: Boolean = false): Triple<RawStats?, Double, Double> {
        val dev = cameraDevice ?: return Triple(null, seconds, System.nanoTime() / 1e9)
        val surf = imageReader?.surface ?: return Triple(null, seconds, System.nanoTime() / 1e9)
        if (captureSession == null && _running.value) {
            val targets = buildList {
                previewSurface?.takeIf { it.isValid }?.let { add(it) }
                add(surf)
            }
            if (configureSession(targets) == null) {
                startPreviewRepeating()
            }
        }
        val sess = captureSession ?: return Triple(null, seconds, System.nanoTime() / 1e9)
        val d = clamp(seconds, minDuration, maxDuration)
        val started = System.nanoTime() / 1e9

        val stats = withTimeoutOrNull(((d + 8.0) * 1000.0).toLong()) {
            suspendCancellableCoroutine<RawStats?> { cont ->
                pendingLearnsWhite = !isDark
                pendingCapture = { st -> if (cont.isActive) cont.resume(st) }
                cont.invokeOnCancellation { pendingCapture = null }
                try {
                    val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                        addTarget(surf)
                        applyManualControls(this, d)
                    }.build()
                    sess.capture(req, object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureFailed(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            failure: CaptureFailure
                        ) {
                            val cb = pendingCapture
                            pendingCapture = null
                            cb?.invoke(null)
                        }

                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult
                        ) {
                            // RAW image arrives on ImageReader callback
                        }
                    }, handler)
                } catch (e: Exception) {
                    log("Capture error: ${e.message}")
                    val cb = pendingCapture
                    pendingCapture = null
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
        if (stats == null) {
            pendingCapture = null
        }
        return Triple(stats, d, started + d / 2.0)
    }

    suspend fun measureDark() = mutex.withLock {
        _busy.value = true
        try {
            _message.value = "Measuring with the lens covered…"
            val (c, usedC, _) = shot(minDuration, isDark = true)
            val (a, usedA, _) = shot(DarkLevel.T_SHORT, isDark = true)
            val (b, usedB, _) = shot(DarkLevel.T_LONG, isDark = true)
            if (a == null || b == null || c == null) {
                _message.value = "Couldn't take a photo. Try again."
                return@withLock
            }
            val leak = (0 until 3).maxOf { b.mean[it] - a.mean[it] }
            val flood = (0 until 3).maxOf { a.mean[it] - c.mean[it] }
            if (leak > 120.0 || flood > 120.0) {
                log("Dark rejected: min=${c.mean.maxOrNull()?.toInt()} short=${a.mean.maxOrNull()?.toInt()} long=${b.mean.maxOrNull()?.toInt()}")
                _message.value = "Light is still getting in. Lay the phone screen-up on a flat table so the rear cameras are covered, and try again."
                return@withLock
            }
            val dl = DarkLevel(short = a.mean, long = b.mean, tShort = usedA, tLong = usedB)
            _dark.value = dl
            floorLevel = dl.short.maxOrNull() ?: 0.0
            log(
                String.format(
                    Locale.US,
                    "Dark at 1/%.0fs: %.1f %.1f %.1f; at 1/%.0fs: %.1f %.1f %.1f",
                    1.0 / usedA, a.mean[0], a.mean[1], a.mean[2],
                    1.0 / usedB, b.mean[0], b.mean[1], b.mean[2]
                )
            )
            _message.value = "Ready. Point the box at the centre of the TV."
        } finally {
            _busy.value = false
        }
    }

    suspend fun measure(): Pair<CameraReading?, String?> = mutex.withLock {
        val dl = _dark.value
        if (!ready || dl == null) return@withLock Pair(null, "The camera isn't ready.")
        _busy.value = true
        try {
            var seconds = duration
            for (attempt in 0 until 7) {
                val (stats, used, at) = shot(seconds)
                if (stats == null) {
                    log("Measurement failed: no usable photo")
                    return@withLock Pair(null, "The phone couldn't take a RAW photo.")
                }
                val base = dl.at(used)
                val net = DoubleArray(3) { i -> max(stats.mean[i] - base[i], 0.0) }
                val peak = (net.maxOrNull() ?: 0.0) / max(whiteLevel - (base.maxOrNull() ?: 0.0), 200.0)
                if (stats.clipped || peak > 0.75) {
                    if (used <= minDuration * 1.01) {
                        return@withLock Pair(null, "Too bright for the camera. Move the phone a little further from the TV.")
                    }
                    seconds = used / 4.0
                    continue
                }
                if (peak < 0.15 && used < maxDuration * 0.99) {
                    seconds = min(used * min(0.4 / max(peak, 0.002), 16.0), maxDuration)
                    continue
                }
                duration = used
                val reading = CameraReading(
                    rgb = DoubleArray(3) { i -> net[i] / used },
                    duration = used,
                    uneven = stats.uneven,
                    peak = peak,
                    settings = settings,
                    capturedAt = at
                )
                _lastReading.value = reading
                return@withLock Pair(reading, null)
            }
            Pair(null, "Couldn't find a good exposure for this patch.")
        } finally {
            _busy.value = false
        }
    }
}
