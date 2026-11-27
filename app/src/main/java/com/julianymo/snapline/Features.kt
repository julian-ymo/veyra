package com.julianymo.snapline

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.view.View
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

// ───────────────────────── Blur helpers ─────────────────────────

object Blur {
    /** In-place box blur of an ARGB pixel array (opaque). */
    fun box(px: IntArray, w: Int, h: Int, r: Int) {
        if (r <= 0) return
        val tmp = IntArray(px.size)
        val d = 2 * r + 1
        for (y in 0 until h) {
            val o = y * w
            var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) {
                val c = px[o + i.coerceIn(0, w - 1)]
                sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
            }
            for (x in 0 until w) {
                tmp[o + x] = (0xFF shl 24) or ((sr / d) shl 16) or ((sg / d) shl 8) or (sb / d)
                val cOut = px[o + (x - r).coerceIn(0, w - 1)]
                val cIn = px[o + (x + r + 1).coerceIn(0, w - 1)]
                sr += ((cIn shr 16) and 255) - ((cOut shr 16) and 255)
                sg += ((cIn shr 8) and 255) - ((cOut shr 8) and 255)
                sb += (cIn and 255) - (cOut and 255)
            }
        }
        for (x in 0 until w) {
            var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) {
                val c = tmp[i.coerceIn(0, h - 1) * w + x]
                sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
            }
            for (y in 0 until h) {
                px[y * w + x] = (0xFF shl 24) or ((sr / d) shl 16) or ((sg / d) shl 8) or (sb / d)
                val cOut = tmp[(y - r).coerceIn(0, h - 1) * w + x]
                val cIn = tmp[(y + r + 1).coerceIn(0, h - 1) * w + x]
                sr += ((cIn shr 16) and 255) - ((cOut shr 16) and 255)
                sg += ((cIn shr 8) and 255) - ((cOut shr 8) and 255)
                sb += (cIn and 255) - (cOut and 255)
            }
        }
    }

    /** In-place box blur of a float mask. */
    fun boxF(m: FloatArray, w: Int, h: Int, r: Int) {
        if (r <= 0) return
        val tmp = FloatArray(m.size)
        val d = (2 * r + 1).toFloat()
        for (y in 0 until h) {
            val o = y * w
            var s = 0f
            for (i in -r..r) s += m[o + i.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[o + x] = s / d
                s += m[o + (x + r + 1).coerceIn(0, w - 1)] - m[o + (x - r).coerceIn(0, w - 1)]
            }
        }
        for (x in 0 until w) {
            var s = 0f
            for (i in -r..r) s += tmp[i.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                m[y * w + x] = s / d
                s += tmp[(y + r + 1).coerceIn(0, h - 1) * w + x] - tmp[(y - r).coerceIn(0, h - 1) * w + x]
            }
        }
    }
}

// ───────────────────────── Aperture look (background blur) ─────────────────────────

/**
 * Imitates a wider aperture on fixed-aperture phones: finds people with an on-device model,
 * keeps them sharp and blurs the rest, more at F1.4 than at F5.6. Returns false when no subject is found.
 */
object Bokeh {
    fun apply(bmp: Bitmap, f: Float, focal: Int): Boolean {
        if (f <= 0f || f >= 11f) return false
        val w = bmp.width; val h = bmp.height
        val s = 512f / max(w, h)
        val sw = max(1, (w * s).toInt()); val sh = max(1, (h * s).toInt())
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, true)

        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        val seg = Segmentation.getClient(opts)
        val result = try { Tasks.await(seg.process(InputImage.fromBitmap(small, 0))) } finally { seg.close() }
        val mw = result.width; val mh = result.height
        val buf = result.buffer
        buf.rewind()
        val mask = FloatArray(mw * mh) { buf.float }
        if (mask.count { it > 0.5f } < mask.size * 0.01f) { small.recycle(); return false }
        Blur.boxF(mask, mw, mh, 3); Blur.boxF(mask, mw, mh, 3)

        val r = ((2.8f / f) * (focal.coerceAtLeast(18) / 28f) * 6f).toInt().coerceIn(1, 24)
        val bl = IntArray(sw * sh)
        small.getPixels(bl, 0, sw, 0, 0, sw, sh)
        small.recycle()
        Blur.box(bl, sw, sh, r); Blur.box(bl, sw, sh, r); Blur.box(bl, sw, sh, r)

        val row = IntArray(w)
        val fx = (sw - 1).toFloat() / max(1, w - 1)
        val fy = (sh - 1).toFloat() / max(1, h - 1)
        val mx = (mw - 1).toFloat() / max(1, w - 1)
        val my = (mh - 1).toFloat() / max(1, h - 1)
        for (y in 0 until h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            val by = y * fy; val by0 = by.toInt().coerceAtMost(sh - 1); val by1 = min(by0 + 1, sh - 1); val ty = by - by0
            val ky = y * my; val ky0 = ky.toInt().coerceAtMost(mh - 1); val ky1 = min(ky0 + 1, mh - 1); val tky = ky - ky0
            for (x in 0 until w) {
                val kx = x * mx; val kx0 = kx.toInt().coerceAtMost(mw - 1); val kx1 = min(kx0 + 1, mw - 1); val tkx = kx - kx0
                val m0 = mask[ky0 * mw + kx0] + (mask[ky0 * mw + kx1] - mask[ky0 * mw + kx0]) * tkx
                val m1 = mask[ky1 * mw + kx0] + (mask[ky1 * mw + kx1] - mask[ky1 * mw + kx0]) * tkx
                val keep = (m0 + (m1 - m0) * tky).coerceIn(0f, 1f)
                if (keep > 0.98f) continue
                val bx = x * fx; val bx0 = bx.toInt().coerceAtMost(sw - 1); val bx1 = min(bx0 + 1, sw - 1); val tx = bx - bx0
                val c00 = bl[by0 * sw + bx0]; val c10 = bl[by0 * sw + bx1]
                val c01 = bl[by1 * sw + bx0]; val c11 = bl[by1 * sw + bx1]
                fun ch(shift: Int): Float {
                    val a = ((c00 shr shift) and 255) + (((c10 shr shift) and 255) - ((c00 shr shift) and 255)) * tx
                    val b = ((c01 shr shift) and 255) + (((c11 shr shift) and 255) - ((c01 shr shift) and 255)) * tx
                    return a + (b - a) * ty
                }
                val o = row[x]
                val r2 = (((o shr 16) and 255) * keep + ch(16) * (1f - keep)).toInt().coerceIn(0, 255)
                val g2 = (((o shr 8) and 255) * keep + ch(8) * (1f - keep)).toInt().coerceIn(0, 255)
                val b2 = ((o and 255) * keep + ch(0) * (1f - keep)).toInt().coerceIn(0, 255)
                row[x] = (0xFF shl 24) or (r2 shl 16) or (g2 shl 8) or b2
            }
            bmp.setPixels(row, 0, w, 0, y, w, 1)
        }
        return true
    }
}

// ───────────────────────── Date stamp & borders ─────────────────────────

object Stamp {
    /** Orange film-camera date in the bottom-right corner. */
    fun date(bmp: Bitmap) {
        val c = Canvas(bmp)
        val long = max(bmp.width, bmp.height).toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFF8A2B.toInt()
            textSize = long * 0.032f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
            setShadowLayer(long * 0.004f, 0f, 0f, 0xCCFF5A00.toInt())
        }
        val text = SimpleDateFormat("''yy MM dd", Locale.US).format(Date())
        c.drawText(text, bmp.width - long * 0.04f, bmp.height - long * 0.04f, p)
    }

    /** kind: 1 white, 2 black, 3 film (black with recipe name). Returns a new, larger bitmap. */
    fun border(bmp: Bitmap, kind: Int, recipe: String, focal: Int): Bitmap {
        val pad = (min(bmp.width, bmp.height) * 0.04f).toInt().coerceAtLeast(8)
        val bottom = if (kind == 3) (pad * 2.4f).toInt() else pad
        val out = Bitmap.createBitmap(bmp.width + pad * 2, bmp.height + pad + bottom, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(when (kind) { 1 -> Color.WHITE; 2 -> Color.BLACK; else -> 0xFF111111.toInt() })
        c.drawBitmap(bmp, pad.toFloat(), pad.toFloat(), null)
        if (kind == 3) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = C.AMBER
                textSize = bottom * 0.36f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            }
            val y = bmp.height + pad + bottom * 0.62f
            c.drawText("VEYRA", pad.toFloat(), y, p)
            p.color = 0xFFCFCFCF.toInt(); p.textAlign = Paint.Align.RIGHT
            p.typeface = Typeface.MONOSPACE
            c.drawText("$recipe · ${focal}mm", (out.width - pad).toFloat(), y, p)
        }
        return out
    }
}

// ───────────────────────── Frame alignment for ND stacks ─────────────────────────

/** Small greyscale copy of a frame, used to find how far the phone moved between frames. */
class SmallGray(val g: IntArray, val w: Int, val h: Int, val scale: Int)

object Align {
    fun small(b: Bitmap): SmallGray {
        val scale = max(1, max(b.width, b.height) / 240)
        val w = b.width / scale; val h = b.height / scale
        val g = IntArray(w * h)
        val row = IntArray(b.width)
        for (y in 0 until h) {
            b.getPixels(row, 0, b.width, 0, y * scale, b.width, 1)
            for (x in 0 until w) {
                val c = row[x * scale]
                g[y * w + x] = (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8
            }
        }
        return SmallGray(g, w, h, scale)
    }

    /** Shift (in full-size pixels) to apply to `cur` so it lines up with `ref`. Translation only. */
    fun offset(ref: SmallGray, cur: SmallGray, range: Int = 12): Pair<Int, Int> {
        if (ref.w != cur.w || ref.h != cur.h) return 0 to 0
        val w = ref.w; val h = ref.h
        var best = Long.MAX_VALUE; var bx = 0; var by = 0
        val x0 = w / 4; val x1 = w * 3 / 4; val y0 = h / 4; val y1 = h * 3 / 4
        for (dy in -range..range) for (dx in -range..range) {
            var sum = 0L
            var y = y0
            while (y < y1) {
                var x = x0
                val ry = y * w; val cy = (y + dy).coerceIn(0, h - 1) * w
                while (x < x1) {
                    sum += abs(ref.g[ry + x] - cur.g[cy + (x + dx).coerceIn(0, w - 1)])
                    x += 2
                }
                y += 2
                if (sum >= best) break
            }
            if (sum < best) { best = sum; bx = dx; by = dy }
        }
        return (bx * ref.scale) to (by * ref.scale)
    }
}

// ───────────────────────── QR codes for recipes ─────────────────────────

object Qr {
    fun encode(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m.get(x, y)) Color.BLACK else Color.WHITE
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        b.setPixels(px, 0, size, 0, 0, size, size)
        return b
    }

    fun decode(src: Bitmap): String? {
        val s = min(1f, 1400f / max(src.width, src.height))
        val b = if (s < 1f) Bitmap.createScaledBitmap(src, (src.width * s).toInt(), (src.height * s).toInt(), true) else src
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return try {
            MultiFormatReader().decode(
                BinaryBitmap(HybridBinarizer(RGBLuminanceSource(b.width, b.height, px))),
                mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
            ).text
        } catch (e: Exception) { null }
    }
}

// ───────────────────────── GPS ─────────────────────────

object Geo : LocationListener {
    @Volatile var latest: Location? = null
    private var lm: LocationManager? = null

    fun allowed(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(ctx: Context) {
        if (!allowed(ctx)) return
        val m = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm = m
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            try {
                m.getLastKnownLocation(p)?.let { if (latest == null || it.time > (latest?.time ?: 0L)) latest = it }
                if (m.isProviderEnabled(p)) m.requestLocationUpdates(p, 20_000L, 25f, this, Looper.getMainLooper())
            } catch (e: Exception) { }
        }
    }

    fun stop() {
        try { lm?.removeUpdates(this) } catch (e: Exception) { }
        lm = null
    }

    override fun onLocationChanged(location: Location) { latest = location }
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
}

// ───────────────────────── Recipe suggestion from the light ─────────────────────────

object Suggest {
    /** Exposure value at ISO 100 from what the camera is metering. */
    fun ev100(expNs: Long, iso: Int, fNumber: Float): Double {
        val t = expNs / 1e9
        if (t <= 0 || iso <= 0) return 10.0
        return ln((fNumber * fNumber) / t) / ln(2.0) - ln(iso / 100.0) / ln(2.0)
    }

    fun label(ev: Double) = when {
        ev >= 13 -> "Bright sun"
        ev >= 10 -> "Daylight"
        ev >= 7 -> "Shade / overcast"
        ev >= 4 -> "Indoors"
        else -> "Night"
    }

    fun pick(store: RecipeStore, ev: Double): Recipe? {
        val bases = when {
            ev >= 13 -> listOf(6, 1, 10, 0)
            ev >= 10 -> listOf(6, 7, 9, 0)
            ev >= 7 -> listOf(7, 9, 8, 0)
            ev >= 4 -> listOf(7, 3, 9, 0)
            else -> listOf(5, 4, 2, 8)
        }
        for (b in bases) store.list.firstOrNull { it.base == b }?.let { return it }
        return null
    }
}

// ───────────────────────── Live histogram ─────────────────────────

class HistView(ctx: Context) : View(ctx) {
    var bins = FloatArray(32)
        set(v) { field = v; invalidate() }
    var clip = 0f
    private val bar = Paint().apply { color = 0xCCEDEDED.toInt() }
    private val bg = Paint().apply { color = 0x99000000.toInt() }
    private val warn = Paint().apply { color = C.RED }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        c.drawRoundRect(0f, 0f, w, h, 8f, 8f, bg)
        val mx = bins.maxOrNull()?.takeIf { it > 0f } ?: return
        val bw = (w - 8f) / bins.size
        for (i in bins.indices) {
            val bh = (bins[i] / mx) * (h - 8f)
            c.drawRect(4f + i * bw, h - 4f - bh, 4f + (i + 1) * bw - 1f, h - 4f, if (i == bins.size - 1 && clip > 0.01f) warn else bar)
        }
    }
}
