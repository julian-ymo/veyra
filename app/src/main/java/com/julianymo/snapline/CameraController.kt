package com.julianymo.snapline

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Surface
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class ShotSettings {
    var mode = 1          // 0 P, 1 Av, 2 Tv, 3 TAv, 4 M
    var shutterNs = 4_000_000L
    var iso = 0           // 0 = auto
    var ev = 0f
    var focusMode = 0     // 0 Snap, 1 AF, 2 MF
    var snapM = 2f        // 0 = infinity
    var mfDiopter = 0f
    var aperture = 0f
    var meter = 0         // 0 multi, 1 centre, 2 spot, 3 highlight-weighted
}

class Shot(val jpeg: ByteArray?, val raw: Image?, val rawChars: CameraCharacteristics?, val rawResult: CaptureResult?)

/** Talks to Camera2: opens any physical lens, runs the preview and takes full-quality JPEG + RAW captures. */
class CameraController(ctx: Context, private val listener: Listener) {
    interface Listener {
        fun onCameraReady(lens: Lens, previewSize: Size)
        fun onCameraError(msg: String)
        fun onMeter(expNs: Long, iso: Int)
        fun onLensFailed(lens: Lens)
    }

    private val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("camera").apply { start() }
    val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var afRegions: Array<MeteringRectangle>? = null
    private var openToken = 0
    private var lastMeterPost = 0L

    @Volatile var lens: Lens? = null; private set
    @Volatile var chars: CameraCharacteristics? = null; private set
    @Volatile var physChars: CameraCharacteristics? = null; private set
    @Volatile var rawActive = false; private set
    val s = ShotSettings()
    /** Auto-ISO in Tv / TAv needs one real meter reading first; until then the preview runs on auto exposure. */
    @Volatile var metered = false; private set
    private var meterFrames = 0
    /** Correction from the live picture brightness, so auto-ISO follows the scene in Tv / TAv. */
    @Volatile var isoMul = 1f; private set
    @Volatile var aeExp = 10_000_000L
    @Volatile var aeIso = 100

    @SuppressLint("MissingPermission")
    /** True while the main camera shoots at its full sensor resolution (e.g. 50MP). */
    @Volatile var hiResActive = false; private set
    @Volatile var hiResSize: Size? = null; private set
    /** True when 50MP+ comes from the Android 12 maximum-resolution sensor mode (needs the pixel-mode flag). */
    @Volatile private var hiResPixelMode = false
    /** Highlight-weighted metering: extra negative EV while bright areas clip. */
    @Volatile var hlComp = 0f; private set
    private var lastHl = 0L

    fun open(l: Lens, st: SurfaceTexture, wantRaw: Boolean, wantHiRes: Boolean = false) {
        handler.post {
            closeInternal()
            val token = ++openToken
            lens = l
            zoomFallback = false
            afRegions = null      // a tap spot from another lens means nothing here
            metered = false
            meterFrames = 0
            isoMul = 1f
            try {
                val ch = cm.getCameraCharacteristics(l.cameraId)
                chars = ch
                val pc = if (l.physicalId != null) cm.getCameraCharacteristics(l.physicalId) else ch
                physChars = pc
                val map = pc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?: ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?: throw IllegalStateException("No stream map")
                val prev = pickPreview(map.getOutputSizes(SurfaceTexture::class.java) ?: arrayOf(Size(1440, 1080)))
                st.setDefaultBufferSize(prev.width, prev.height)
                var jpegSize = pickLargest(map.getOutputSizes(ImageFormat.JPEG) ?: arrayOf(prev))
                hiResActive = false; hiResSize = null; hlComp = 0f
                hiResPixelMode = false
                if (wantHiRes && l.hiResOk && l.physicalId == null) {
                    // 1) the phone's "high resolution" JPEG sizes (how Samsung and others offer 50MP+)
                    val hr = map.getHighResolutionOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
                    if (hr != null && hr.width.toLong() * hr.height > jpegSize.width.toLong() * jpegSize.height) {
                        jpegSize = hr; hiResActive = true; hiResSize = hr
                    }
                    // 2) Android 12+ maximum-resolution sensor mode
                    if (Build.VERSION.SDK_INT >= 31) {
                        val maxMap = pc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                        val big = maxMap?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
                        if (big != null && big.width.toLong() * big.height > jpegSize.width.toLong() * jpegSize.height) {
                            jpegSize = big; hiResActive = true; hiResSize = big; hiResPixelMode = true
                        }
                    }
                    AppLog.add("hires sizes: highRes=$hr maxRes=${if (hiResPixelMode) jpegSize else null} using=${if (hiResActive) jpegSize else "normal"}")
                }
                jpegReader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2)
                if (wantRaw && l.rawOk && !hiResActive) {
                    val rs = map.getOutputSizes(ImageFormat.RAW_SENSOR)
                    if (rs != null && rs.isNotEmpty()) {
                        val big = rs.maxByOrNull { it.width.toLong() * it.height }!!
                        rawReader = ImageReader.newInstance(big.width, big.height, ImageFormat.RAW_SENSOR, 3)
                    }
                }
                previewSurface = Surface(st)
                cm.openCamera(l.cameraId, object : CameraDevice.StateCallback() {
                    override fun onOpened(d: CameraDevice) {
                        if (token != openToken) { d.close(); return }
                        device = d
                        createSession(d, l, prev, token, rawReader != null)
                    }
                    override fun onDisconnected(d: CameraDevice) {
                        d.close(); if (device === d) device = null
                    }
                    override fun onError(d: CameraDevice, error: Int) {
                        d.close(); if (device === d) device = null
                        fail("Camera error $error")
                    }
                }, handler)
            } catch (e: Exception) {
                fail(e.message ?: "Could not open camera")
            }
        }
    }

    /** True when this phone won't stream a hidden lens directly, so we reach it through the zoom ratio instead. */
    @Volatile var zoomFallback = false; private set

    private fun createSession(d: CameraDevice, l: Lens, prev: Size, token: Int, withRaw: Boolean) {
        val surfaces = mutableListOf(previewSurface!!, jpegReader!!.surface)
        val rr = if (withRaw && !zoomFallback) rawReader else null
        if (rr != null) surfaces.add(rr.surface)
        val usePhysical = l.physicalId != null && !zoomFallback

        fun retry(): Boolean {
            if (token != openToken) return true
            if (rr != null) { createSession(d, l, prev, token, false); return true }
            if (l.physicalId != null && !zoomFallback && Build.VERSION.SDK_INT >= 30) {
                zoomFallback = true
                createSession(d, l, prev, token, false); return true
            }
            return false
        }

        val stateCb = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(ss: CameraCaptureSession) {
                if (token != openToken) { ss.close(); return }
                session = ss
                rawActive = rr != null
                startPreview()
                main.post { listener.onCameraReady(l, prev) }
            }
            override fun onConfigureFailed(ss: CameraCaptureSession) {
                if (hiResActive && token == openToken) {
                    // Full-resolution stream refused: fall back to the normal size.
                    hiResActive = false; hiResSize = null; hiResPixelMode = false
                    AppLog.add("hi-res session refused, using normal size")
                    val map = physChars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    val js = map?.getOutputSizes(ImageFormat.JPEG)?.let { pickLargest(it) }
                    if (js != null) {
                        try { jpegReader?.close() } catch (e: Exception) { }
                        jpegReader = ImageReader.newInstance(js.width, js.height, ImageFormat.JPEG, 2)
                        createSession(d, l, prev, token, withRaw); return
                    }
                }
                if (!retry()) lensFailed(l)
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                val jpegSurface = jpegReader!!.surface
                val outs = surfaces.map { sf ->
                    OutputConfiguration(sf).apply {
                        if (usePhysical) setPhysicalCameraId(l.physicalId)
                        if (hiResPixelMode && sf === jpegSurface && Build.VERSION.SDK_INT >= 31) {
                            addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                        }
                    }
                }
                val exec = Executor { r -> handler.post(r) }
                val cfg = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outs, exec, stateCb)
                if (usePhysical && Build.VERSION.SDK_INT >= 29) {
                    val ok = try { d.isSessionConfigurationSupported(cfg) } catch (e: Exception) { true }
                    if (!ok) { if (!retry()) lensFailed(l); return }
                }
                d.createCaptureSession(cfg)
            } else {
                @Suppress("DEPRECATION")
                d.createCaptureSession(surfaces, stateCb, handler)
            }
        } catch (e: Exception) {
            if (!retry()) lensFailed(l)
        }
    }

    private fun lensFailed(l: Lens) { main.post { listener.onLensFailed(l) } }

    private fun fail(msg: String) { main.post { listener.onCameraError(msg) } }

    private fun pickPreview(sizes: Array<Size>): Size {
        val fourThree = sizes.filter { abs(it.width.toFloat() / it.height - 4f / 3f) < 0.02f && it.width <= 1920 }
        return fourThree.maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.filter { it.width <= 1920 }.maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.first()
    }

    private fun pickLargest(sizes: Array<Size>): Size {
        val big = sizes.maxByOrNull { it.width.toLong() * it.height }!!
        val fourThree = sizes.filter { abs(it.width.toFloat() / it.height - 4f / 3f) < 0.02f }
            .maxByOrNull { it.width.toLong() * it.height }
        // Use the 4:3 full-sensor size unless a wider size is much bigger.
        return if (fourThree != null && fourThree.width.toLong() * fourThree.height * 1.2 >= big.width.toLong() * big.height) fourThree else big
    }

    private fun physResult(result: TotalCaptureResult): CaptureResult {
        val pid = lens?.physicalId
        if (pid != null && Build.VERSION.SDK_INT >= 28) {
            result.physicalCameraResults[pid]?.let { return it }
        }
        return result
    }

    private val meterCb = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(ss: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val r = physResult(result)
            val ae = r.get(CaptureResult.CONTROL_AE_MODE) ?: result.get(CaptureResult.CONTROL_AE_MODE)
            val exp = r.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val iso = r.get(CaptureResult.SENSOR_SENSITIVITY) ?: result.get(CaptureResult.SENSOR_SENSITIVITY)
            if (ae != null && ae != CaptureResult.CONTROL_AE_MODE_OFF) {
                if (exp != null) aeExp = exp
                if (iso != null) aeIso = iso
                isoMul = 1f
                val state = result.get(CaptureResult.CONTROL_AE_STATE)
                meterFrames++
                if (!metered && (state == CaptureResult.CONTROL_AE_STATE_CONVERGED || meterFrames > 30)) {
                    metered = true
                    if (s.mode >= 2) update()
                }
            }
            val now = System.currentTimeMillis()
            if (now - lastMeterPost > 300 && exp != null && iso != null) {
                lastMeterPost = now
                main.post { listener.onMeter(exp, iso) }
            }
        }
    }

    private fun startPreview() {
        val d = device ?: return
        val ss = session ?: return
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(previewSurface!!)
            applySettings(b, false)
            previewBuilder = b
            ss.setRepeatingRequest(b.build(), meterCb, handler)
        } catch (e: Exception) { }
    }

    /** Re-apply settings to the live preview. */
    fun update() {
        handler.post {
            val b = previewBuilder ?: return@post
            val ss = session ?: return@post
            try {
                applySettings(b, false)
                ss.setRepeatingRequest(b.build(), meterCb, handler)
            } catch (e: Exception) { }
        }
    }

    /** AE metering area for centre-weighted and spot metering (tap point wins for spot). */
    private fun meterRegion(): Array<MeteringRectangle>? {
        if (s.meter != 1 && s.meter != 2) return null
        if (s.meter == 2) afRegions?.let { return it }
        val act = chars?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val frac = if (s.meter == 1) 0.6f else 0.12f
        val w = (act.width() * frac).toInt(); val h = (act.height() * frac).toInt()
        val l = act.left + (act.width() - w) / 2; val t = act.top + (act.height() - h) / 2
        return arrayOf(MeteringRectangle(Rect(l, t, l + w, t + h), MeteringRectangle.METERING_WEIGHT_MAX))
    }

    /** Highlight-weighted metering: pull exposure down while more than ~1.5% of the picture is clipped. */
    fun feedClip(clipFrac: Float) {
        handler.post {
            if (s.meter != 3 || s.mode >= 2) { if (hlComp != 0f) { hlComp = 0f; update() }; return@post }
            val now = System.currentTimeMillis()
            if (now - lastHl < 350) return@post
            val old = hlComp
            if (clipFrac > 0.015f) hlComp = (hlComp - 1f / 3f).coerceAtLeast(-2.7f)
            else if (clipFrac < 0.004f && hlComp < 0f) hlComp = (hlComp + 1f / 3f).coerceAtMost(0f)
            if (hlComp != old) { lastHl = now; update() }
        }
    }

    private fun autoIso() = s.mode >= 2 && !(s.mode == 4 && s.iso > 0)

    /** Live brightness (0..1, before the recipe) from the viewfinder. Nudges auto-ISO toward a normal exposure. */
    fun feedLuma(mean: Float) {
        handler.post {
            val l = lens ?: return@post
            if (!metered || !l.manualOk || !autoIso() || mean <= 0.001f) return@post
            val factor = Math.pow((0.45 / mean), 2.2).coerceIn(0.25, 4.0)
            if (Math.abs(Math.log(factor)) < 0.12) return@post
            isoMul = (isoMul * Math.pow(factor, 0.5).toFloat()).coerceIn(1f / 64f, 64f)
            update()
        }
    }

    fun manualIso(expNs: Long): Int {
        val target = aeExp.toDouble() * aeIso / expNs * 2.0.pow(s.ev.toDouble()) * isoMul
        return target.toInt()
    }

    private fun applySettings(b: CaptureRequest.Builder, still: Boolean) {
        val l = lens ?: return
        val pc = physChars ?: return
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        b.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        val manual = l.manualOk && s.mode >= 2 && (metered || (s.mode == 4 && s.iso > 0))
        if (manual) {
            val expRange = pc.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val isoRange = pc.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            var exp = s.shutterNs
            if (expRange != null) exp = exp.coerceIn(expRange.lower, expRange.upper)
            var iso = if (s.mode == 4 && s.iso > 0) s.iso else manualIso(exp)
            if (!still && exp > 66_000_000L) {
                // Keep the preview fluid for long exposures: same brightness, shorter frames.
                iso = (iso.toDouble() * exp / 66_000_000L).toInt()
                exp = 66_000_000L
            }
            if (isoRange != null) iso = iso.coerceIn(isoRange.lower, isoRange.upper)
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exp)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, max(exp, 33_333_333L))
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            val step = pc.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: (1f / 3f)
            val range = pc.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            var idx = Math.round(s.ev / step)
            if (range != null) idx = idx.coerceIn(range.lower, range.upper)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, idx)
            idx = Math.round((s.ev + hlComp) / step)
            if (range != null) idx = idx.coerceIn(range.lower, range.upper)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, idx)
            meterRegion()?.let { if (afRegions == null || s.meter == 2) b.set(CaptureRequest.CONTROL_AE_REGIONS, it) }
        }

        val minF = l.minFocus
        if (minF > 0f) {
            when (s.focusMode) {
                0 -> {
                    b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    b.set(CaptureRequest.LENS_FOCUS_DISTANCE, if (s.snapM <= 0f) 0f else min(minF, 1f / s.snapM))
                }
                2 -> {
                    b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    b.set(CaptureRequest.LENS_FOCUS_DISTANCE, s.mfDiopter.coerceIn(0f, minF))
                }
                else -> {
                    // Continuous AF until you tap; a tap focuses once on that spot and holds it
                    // (AUTO mode — many phones ignore tap regions in continuous mode).
                    val tapped = afRegions
                    b.set(CaptureRequest.CONTROL_AF_MODE,
                        if (tapped != null) CaptureRequest.CONTROL_AF_MODE_AUTO else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    if (tapped != null) {
                        if (maxAf(l) > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, tapped)
                        if (maxAe(l) > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, tapped)
                    }
                }
            }
        }
        if (zoomFallback && Build.VERSION.SDK_INT >= 30) {
            val range = chars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            var z = l.eq.toFloat() / LensScanner.mainEq
            if (range != null) z = z.coerceIn(range.lower, range.upper)
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, z)
        }
        if (l.apertures.size > 1 && s.aperture > 0f) b.set(CaptureRequest.LENS_APERTURE, s.aperture)
        if (l.ois) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
    }

    /** Tap to focus. nx, ny are 0..1 in sensor coordinates. */
    private fun maxAf(l: Lens): Int = (physChars ?: chars)?.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
    private fun maxAe(l: Lens): Int = (physChars ?: chars)?.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0

    /** Back to continuous AF (after a tap lock), e.g. when the lens or focus mode changes. */
    fun clearTapFocus() {
        handler.post {
            if (afRegions == null) return@post
            afRegions = null
            val b = previewBuilder ?: return@post
            val ss = session ?: return@post
            try {
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                ss.capture(b.build(), null, handler)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                update()
            } catch (e: Exception) { }
        }
    }

    fun tapFocus(nx: Float, ny: Float) {
        handler.post {
            val ch = chars ?: return@post
            val act: Rect = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return@post
            val half = (min(act.width(), act.height()) * 0.08f).toInt()
            val cx = (act.left + nx * act.width()).toInt()
            val cy = (act.top + ny * act.height()).toInt()
            val r = Rect(
                max(act.left, cx - half), max(act.top, cy - half),
                min(act.right, cx + half), min(act.bottom, cy + half)
            )
            afRegions = arrayOf(MeteringRectangle(r, MeteringRectangle.METERING_WEIGHT_MAX - 1))
            val b = previewBuilder ?: return@post
            val ss = session ?: return@post
            try {
                // 1) cancel any earlier focus lock, 2) switch to single AF on the new spot and start it,
                // 3) keep previewing with the trigger idle so the lock holds.
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                ss.capture(b.build(), null, handler)
                applySettings(b, false)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                ss.setRepeatingRequest(b.build(), meterCb, handler)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                ss.capture(b.build(), null, handler)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            } catch (e: Exception) { AppLog.add("tap focus failed: ${e.message}") }
        }
    }

    /** Full-quality capture. done() runs on the camera thread. */
    fun capture(jpegOrientation: Int, withRaw: Boolean, done: (Shot) -> Unit) {
        handler.post {
            val d = device; val ss = session; val jr = jpegReader
            if (d == null || ss == null || jr == null) { done(Shot(null, null, null, null)); return@post }
            val rr = if (withRaw && rawActive) rawReader else null
            var jpeg: ByteArray? = null
            var raw: Image? = null
            var res: CaptureResult? = null
            var finished = false
            fun check() {
                if (finished) return
                if (jpeg != null && (rr == null || (raw != null && res != null))) {
                    finished = true
                    jr.setOnImageAvailableListener(null, null)
                    rr?.setOnImageAvailableListener(null, null)
                    done(Shot(jpeg, raw, physChars, res))
                }
            }
            jr.setOnImageAvailableListener({ reader ->
                val img = try { reader.acquireNextImage() } catch (e: Exception) { null }
                if (img != null) {
                    val buf = img.planes[0].buffer
                    val arr = ByteArray(buf.remaining())
                    buf.get(arr)
                    img.close()
                    if (jpeg == null) jpeg = arr
                    check()
                }
            }, handler)
            rr?.setOnImageAvailableListener({ reader ->
                val img = try { reader.acquireNextImage() } catch (e: Exception) { null }
                if (img != null) {
                    if (raw == null) raw = img else img.close()
                    check()
                }
            }, handler)
            try {
                val b = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                if (!hiResActive) b.addTarget(previewSurface!!)
                b.addTarget(jr.surface)
                if (hiResPixelMode && Build.VERSION.SDK_INT >= 31) {
                    b.set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                }
                if (rr != null) b.addTarget(rr.surface)
                applySettings(b, true)
                b.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
                b.set(CaptureRequest.JPEG_QUALITY, 100.toByte())
                ss.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(s2: CameraCaptureSession, rq: CaptureRequest, result: TotalCaptureResult) {
                        res = physResult(result)
                        check()
                    }
                    override fun onCaptureFailed(s2: CameraCaptureSession, rq: CaptureRequest, failure: CaptureFailure) {
                        if (!finished) {
                            finished = true
                            raw?.close()
                            done(Shot(null, null, null, null))
                        }
                    }
                }, handler)
            } catch (e: Exception) {
                if (!finished) { finished = true; done(Shot(null, null, null, null)) }
            }
        }
    }

    fun close() { handler.post { closeInternal() } }

    private fun closeInternal() {
        try { session?.close() } catch (e: Exception) { }
        session = null
        try { device?.close() } catch (e: Exception) { }
        device = null
        try { jpegReader?.close() } catch (e: Exception) { }
        jpegReader = null
        try { rawReader?.close() } catch (e: Exception) { }
        rawReader = null
        try { previewSurface?.release() } catch (e: Exception) { }
        previewSurface = null
        previewBuilder = null
        afRegions = null
        rawActive = false
    }

    fun release() {
        close()
        thread.quitSafely()
    }
}
