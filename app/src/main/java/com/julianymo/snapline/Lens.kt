package com.julianymo.snapline

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One real camera on the phone, with its full-frame equivalent focal length. */
data class Lens(
    val cameraId: String,
    val physicalId: String?,
    val eq: Int,
    val mp: Int,          // normal (binned) resolution
    val maxMp: Int = mp,  // full sensor resolution when the app can shoot it, else = mp
    val rawOk: Boolean,
    val manualOk: Boolean,
    val apertures: FloatArray,
    val minFocus: Float,
    val ois: Boolean,
    val hiResOk: Boolean,
    val front: Boolean = false,
    val sensorOrientation: Int,
) {
    var zoom: String = "1×"
    var name: String = "Main"
    val key: String get() = cameraId + "/" + (physicalId ?: "")
}

object LensScanner {
    var mainEq = 24

    fun scan(ctx: Context): List<Lens> {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val found = mutableListOf<Lens>()
        val ids = try { cm.cameraIdList.toList() } catch (e: Exception) { emptyList() }
        var mainId: String? = null
        for (id in ids) {
            val ch = try { cm.getCameraCharacteristics(id) } catch (e: Exception) { continue }
            if (ch.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
            if (mainId == null) mainId = id
            make(id, null, ch)?.let { found.add(it) }
            val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
            if (Build.VERSION.SDK_INT >= 28 &&
                caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
            ) {
                for (pid in ch.physicalCameraIds) {
                    val pc = try { cm.getCameraCharacteristics(pid) } catch (e: Exception) { continue }
                    make(id, pid, pc)?.let { found.add(it) }
                }
            }
        }
        // Some tablets and Chromebooks have no back camera: use the front or an external (USB) camera instead.
        if (found.isEmpty()) {
            for (id in ids) {
                val ch = try { cm.getCameraCharacteristics(id) } catch (e: Exception) { continue }
                if (ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) continue
                if (mainId == null) mainId = id
                make(id, null, ch)?.let { found.add(it) }
            }
        }
        if (found.isEmpty()) return emptyList()

        // One entry per focal length: prefer cameras that open on their own, then the main camera id.
        val sorted = found.sortedWith(compareBy<Lens>({ it.eq }, { if (it.physicalId == null) 0 else 1 }, { if (it.cameraId == mainId) 0 else 1 }))
        val out = mutableListOf<Lens>()
        for (l in sorted) {
            val dup = out.indexOfFirst { abs(it.eq - l.eq) <= it.eq * 0.1f }
            if (dup < 0) out.add(l)
            else {
                val cur = out[dup]
                // Same focal length: keep the one that can shoot the most pixels, then the one that opens on its own.
                // Same focal length: a camera that opens on its own always wins (hidden sub-cameras may be
                // locked); between equals, the one that can shoot the most pixels, then the main camera id.
                val lOwn = l.physicalId == null; val cOwn = cur.physicalId == null
                val better = (lOwn && !cOwn) ||
                    (lOwn == cOwn && l.maxMp > cur.maxMp) ||
                    (lOwn == cOwn && l.maxMp == cur.maxMp && l.cameraId == mainId && cur.cameraId != mainId)
                if (better) out[dup] = l
            }
        }
        // The main camera = the most powerful normal lens (18–40mm): most pixels, then the phone's own
        // main camera id. With no lens in that range, the lens closest to 25mm.
        val normal = out.filter { it.eq in 18..40 }
        val main = normal.sortedWith(compareBy<Lens>({ if (it.physicalId == null) 0 else 1 }, { -it.maxMp }, { -it.mp }, { if (it.cameraId == mainId) 0 else 1 }, { abs(it.eq - 25) })).firstOrNull()
            ?: out.minByOrNull { abs(it.eq - 25) }!!
        mainEq = main.eq
        for (l in out) {
            val x = l.eq.toFloat() / main.eq
            l.zoom = if (l === main) "1×" else if (x < 1f) String.format(java.util.Locale.US, "%.1f×", x) else "${x.roundToInt()}×"
            l.name = when {
                l === main -> "Main"
                x < 1f -> "Ultra-wide"
                else -> "Tele ${l.zoom}"
            }
        }
        return out
    }

    private fun make(id: String, pid: String?, ch: CameraCharacteristics): Lens? {
        val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        if (!caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) return null
        val f = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val size = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val diag = sqrt(size.width * size.width + size.height * size.height)
        if (diag <= 0f) return null
        val eq = (f * 43.27f / diag).roundToInt()
        if (eq < 8 || eq > 1200) return null
        // Normal resolution = the biggest JPEG the phone really hands over (not the sensor array size,
        // which on 50MP sensors can already say 50MP while photos come out at 12MP).
        val arrayPx = ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.let { it.width.toLong() * it.height } ?: 0L
        val px = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(android.graphics.ImageFormat.JPEG)
            ?.maxOfOrNull { it.width.toLong() * it.height } ?: arrayPx
        val hiRes = pid == null && Build.VERSION.SDK_INT >= 31 &&
            caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR)
        var maxPx = px
        // Many phones (Samsung, Xiaomi…) list their 50/108/200MP size as a "high resolution" output
        // instead of the Android 12 maximum-resolution mode.
        val hrPx = if (pid == null) ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getHighResolutionOutputSizes(android.graphics.ImageFormat.JPEG)
            ?.maxOfOrNull { it.width.toLong() * it.height } ?: 0L else 0L
        maxPx = maxOf(maxPx, hrPx)
        if (hiRes) {
            ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                ?.getOutputSizes(android.graphics.ImageFormat.JPEG)
                ?.maxOfOrNull { it.width.toLong() * it.height }
                ?.let { maxPx = maxOf(maxPx, it) }
        }
        val ois = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        return Lens(
            cameraId = id,
            physicalId = pid,
            eq = eq,
            mp = (px / 1_000_000.0).roundToInt(),
            maxMp = (maxPx / 1_000_000.0).roundToInt(),
            rawOk = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW),
            manualOk = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR),
            apertures = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES) ?: FloatArray(0),
            minFocus = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
            ois = ois,
            hiResOk = (hiRes || hrPx > 0L) && maxPx > px,
            sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
            front = ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT,
        )
    }

    /** Focal lengths shown on the ruler: every real lens, plus 28/35/50 crops from the main camera. */
    fun stops(lenses: List<Lens>): List<Pair<Int, Boolean>> {
        val out = lenses.map { it.eq to true }.toMutableList()
        val main = lenses.firstOrNull { it.name == "Main" } ?: return out
        val nextEq = lenses.filter { it.eq > main.eq }.minOfOrNull { it.eq } ?: Int.MAX_VALUE
        for (c in listOf(28, 35, 50)) {
            if (c > main.eq * 1.05f && c < nextEq * 0.95f && out.none { abs(it.first - c) <= 2 }) out.add(c to false)
        }
        return out.sortedBy { it.first }
    }

    /** Which camera to use for a focal length: the longest real lens that is not longer than it. */
    fun lensFor(lenses: List<Lens>, focal: Int): Lens? =
        lenses.filter { it.eq <= focal + 1 }.maxByOrNull { it.eq } ?: lenses.minByOrNull { it.eq }
}
