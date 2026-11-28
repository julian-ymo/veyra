package com.julianymo.snapline

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min

/** Everything needed to turn a capture into the final photo. */
data class ShotMeta(
    val recipe: Recipe,
    val cropK: Float,      // 1 = full lens, <1 = 28/35/50 crop
    val ratio: Int,        // index into Opt.RATIOS
    val flip: Boolean,     // frame turned 90°
    val focal: Int,        // equivalent focal length of the result
    val dngOrientation: Int,
    val bokehF: Float = 0f,             // aperture blur look (0 = off)
    val stamp: Boolean = false,         // date stamp
    val border: BorderCfg? = null,      // null = no border
    val exposure: String = "",          // e.g. "28mm F1.8 1/250 ISO200", for the border text
    val location: android.location.Location? = null,
)

object Pipeline {
    fun exifOrientation(bytes: ByteArray): Int = try {
        ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: Exception) { ExifInterface.ORIENTATION_NORMAL }

    fun exifOrientation(input: InputStream): Int = try {
        ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: Exception) { ExifInterface.ORIENTATION_NORMAL }

    fun degrees(o: Int) = when (o) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }

    fun exifFromDegrees(d: Int) = when ((d % 360 + 360) % 360) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    /** Biggest photo we can safely hold in memory on this phone (we need about two copies at once). */
    val safePx: Long get() = (Runtime.getRuntime().maxMemory() / 10L).coerceIn(4_000_000L, 26_000_000L)

    /** Largest single photo we try to process at full size (two copies + headroom), e.g. 50MP or 108MP sensors. */
    val bigPx: Long get() = (Runtime.getRuntime().maxMemory() / 7L).coerceIn(4_000_000L, 210_000_000L)

    /** Aperture blur, date stamp and border, after the recipe. May return a new bitmap (recycling the old). */
    fun finish(bmp: Bitmap, meta: ShotMeta): Bitmap {
        if (meta.bokehF > 0f) {
            try { Bokeh.apply(bmp, meta.bokehF, meta.focal) } catch (e: Throwable) { }
        }
        var out = bmp
        if (meta.stamp) try { Stamp.date(out) } catch (e: Throwable) { }
        val cfg = meta.border
        if (cfg != null) {
            // Very large photos: if memory runs out, shrink a little and try again instead of skipping the border.
            for (attempt in 0..2) {
                try {
                    val b = Stamp.border(out, cfg, cfg.rightText(meta.recipe.name, meta.exposure))
                    if (b !== out) { out.recycle(); out = b }
                    break
                } catch (e: OutOfMemoryError) {
                    AppLog.add("border OOM at ${out.width}x${out.height}, shrinking")
                    val s = Bitmap.createScaledBitmap(out, (out.width * 0.7f).toInt(), (out.height * 0.7f).toInt(), true)
                    if (s !== out) { out.recycle(); out = s }
                } catch (e: Throwable) { AppLog.add("border failed", e); break }
            }
        }
        return out
    }

    fun decode(bytes: ByteArray, maxPx: Long = safePx): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        val full = o.outWidth.toLong() * o.outHeight
        if (full <= 0L) return null
        if (full <= maxPx) return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
        } catch (e: OutOfMemoryError) { null }
        // Too big: shrink only as much as needed (not just by halves, which turns 50MP into 12MP).
        var ss = 1
        while (full / ((ss * 2L) * (ss * 2L)) >= maxPx) ss *= 2
        val scale = Math.sqrt(maxPx.toDouble() / (full.toDouble() / (ss.toLong() * ss)))
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = ss; inPreferredConfig = Bitmap.Config.ARGB_8888
                if (scale < 0.999) { inScaled = true; inDensity = 10000; inTargetDensity = (10000 * scale).toInt().coerceAtLeast(1) }
            })
        } catch (e: OutOfMemoryError) {
            try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                    inSampleSize = ss * 2; inPreferredConfig = Bitmap.Config.ARGB_8888
                })
            } catch (e2: OutOfMemoryError) { null }
        }
    }

    /** Crop rectangle for the ratio, frame orientation and 28/35/50 crop. */
    fun cropRect(w: Int, h: Int, ratio: Int, flip: Boolean, k: Float): Rect {
        val r = Opt.RATIOS[ratio.coerceIn(0, Opt.RATIOS.size - 1)]
        val long = max(r[0], r[1]).toFloat()
        val short = min(r[0], r[1]).toFloat()
        var land = w >= h
        if (flip) land = !land
        val aspect = if (land) long / short else short / long
        var cw = w.toFloat()
        var ch = cw / aspect
        if (ch > h) { ch = h.toFloat(); cw = ch * aspect }
        cw *= k; ch *= k
        val x = ((w - cw) / 2f).toInt()
        val y = ((h - ch) / 2f).toInt()
        return Rect(x, y, x + cw.toInt(), y + ch.toInt())
    }

    /** Rotate, crop and apply the recipe. Recycles src. */
    fun render(src: Bitmap, rotDeg: Int, meta: ShotMeta): Bitmap {
        val rot = (rotDeg % 360 + 360) % 360
        val rw = if (rot % 180 == 0) src.width else src.height
        val rh = if (rot % 180 == 0) src.height else src.width
        val cr = cropRect(rw, rh, meta.ratio, meta.flip, meta.cropK)
        val out = Bitmap.createBitmap(max(1, cr.width()), max(1, cr.height()), Bitmap.Config.ARGB_8888)
        val m = Matrix()
        m.postRotate(rot.toFloat())
        when (rot) {
            90 -> m.postTranslate(src.height.toFloat(), 0f)
            180 -> m.postTranslate(src.width.toFloat(), src.height.toFloat())
            270 -> m.postTranslate(0f, src.width.toFloat())
        }
        m.postTranslate(-cr.left.toFloat(), -cr.top.toFloat())
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        src.recycle()
        Processor.apply(out, meta.recipe, Lut.build(meta.recipe))
        return out
    }

    private val COPY_TAGS = arrayOf(
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
        ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_FLASH, ExifInterface.TAG_APERTURE_VALUE, ExifInterface.TAG_SHUTTER_SPEED_VALUE,
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
    )

    fun saveJpeg(ctx: Context, bmp: Bitmap, name: String, exifFrom: ByteArray?, meta: ShotMeta, quality: Int): Uri? {
        val tmp = File(ctx.cacheDir, "$name.jpg")
        FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        try {
            val e = ExifInterface(tmp.absolutePath)
            if (exifFrom != null) {
                val s = ExifInterface(ByteArrayInputStream(exifFrom))
                for (t in COPY_TAGS) s.getAttribute(t)?.let { e.setAttribute(t, it) }
            }
            e.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            e.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, meta.focal.toString())
            e.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, "Veyra recipe: ${meta.recipe.name}")
            e.setAttribute(ExifInterface.TAG_SOFTWARE, "Veyra")
            e.setAttribute(ExifInterface.TAG_USER_COMMENT, meta.recipe.shareCode())
            meta.location?.let { e.setGpsInfo(it) }
            e.saveAttributes()
        } catch (ex: Exception) { }
        val uri = Store.insert(ctx, "$name.jpg", "image/jpeg") { os -> FileInputStream(tmp).use { it.copyTo(os) } }
        tmp.delete()
        return uri
    }

    fun thumb(bmp: Bitmap, size: Int = 160): Bitmap {
        val s = size.toFloat() / max(bmp.width, bmp.height)
        return Bitmap.createScaledBitmap(bmp, max(1, (bmp.width * s).toInt()), max(1, (bmp.height * s).toInt()), true)
    }
}

/** Saves into DCIM/Veyra through MediaStore, on every Android version. */
object Store {
    const val DIR = "Veyra"

    data class Item(val uri: Uri, val id: Long, val name: String, val mime: String, val date: Long)

    fun insert(ctx: Context, name: String, mime: String, write: (OutputStream) -> Unit): Uri? {
        val cr = ctx.contentResolver
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/" + DIR)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return null
                cr.openOutputStream(uri)?.use { write(it) }
                v.clear()
                v.put(MediaStore.MediaColumns.IS_PENDING, 0)
                cr.update(uri, v, null, null)
                uri
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), DIR)
                dir.mkdirs()
                val f = File(dir, name)
                FileOutputStream(f).use { write(it) }
                val v = ContentValues().apply {
                    put(MediaStore.MediaColumns.DATA, f.absolutePath)
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.DATE_ADDED, System.currentTimeMillis() / 1000)
                }
                cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
            }
        } catch (e: Exception) { null }
    }

    fun list(ctx: Context): List<Item> {
        val out = mutableListOf<Item>()
        val proj = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED
        )
        val sel: String
        val args: Array<String>
        if (Build.VERSION.SDK_INT >= 29) {
            sel = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?"
            args = arrayOf(Environment.DIRECTORY_DCIM + "/" + DIR + "%")
        } else {
            sel = MediaStore.MediaColumns.DATA + " LIKE ?"
            args = arrayOf("%/" + Environment.DIRECTORY_DCIM + "/" + DIR + "/%")
        }
        try {
            ctx.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, sel, args,
                MediaStore.MediaColumns.DATE_ADDED + " DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    out.add(Item(
                        ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id),
                        id, c.getString(1) ?: "", c.getString(2) ?: "", c.getLong(3)
                    ))
                }
            }
        } catch (e: Exception) { }
        return out
    }
}

/** Blends many frames into one: average (ND, multi-exposure) or lighten (interval composite). */
class Stacker {
    var w = 0; var h = 0; var rot = 0; var count = 0
    var firstJpeg: ByteArray? = null
    private var sum: ShortArray? = null
    private var mx: IntArray? = null
    private var ref: SmallGray? = null

    private fun start(b: Bitmap, jpeg: ByteArray): Boolean {
        if (count == 0) {
            w = b.width; h = b.height
            rot = Pipeline.degrees(Pipeline.exifOrientation(jpeg))
            firstJpeg = jpeg
        }
        return b.width == w && b.height == h
    }

    /** align = line each frame up with the first (handheld ND). Off for multi-exposure, which is meant to overlap. */
    fun addAverage(jpeg: ByteArray, align: Boolean = false) {
        val b = Pipeline.decode(jpeg, 13_000_000L) ?: return
        if (!start(b, jpeg)) { b.recycle(); return }
        if (sum == null) sum = ShortArray(w * h * 3)
        val s = sum!!
        var dx = 0; var dy = 0
        if (align) {
            val sg = Align.small(b)
            val r0 = ref
            if (r0 == null) ref = sg else { val o = Align.offset(r0, sg); dx = o.first; dy = o.second }
        }
        val row = IntArray(w)
        for (y in 0 until h) {
            b.getPixels(row, 0, w, 0, (y + dy).coerceIn(0, h - 1), w, 1)
            var k = y * w * 3
            for (x in 0 until w) {
                val c = row[(x + dx).coerceIn(0, w - 1)]
                s[k] = (s[k] + ((c shr 16) and 255)).toShort()
                s[k + 1] = (s[k + 1] + ((c shr 8) and 255)).toShort()
                s[k + 2] = (s[k + 2] + (c and 255)).toShort()
                k += 3
            }
        }
        b.recycle()
        count++
    }

    fun addLighten(jpeg: ByteArray) {
        val b = Pipeline.decode(jpeg, 13_000_000L) ?: return
        if (!start(b, jpeg)) { b.recycle(); return }
        if (mx == null) mx = IntArray(w * h)
        val m = mx!!
        val row = IntArray(w)
        for (y in 0 until h) {
            b.getPixels(row, 0, w, 0, y, w, 1)
            val o = y * w
            for (x in 0 until w) {
                val c = row[x]; val p = m[o + x]
                val r = max((c shr 16) and 255, (p shr 16) and 255)
                val g = max((c shr 8) and 255, (p shr 8) and 255)
                val bl = max(c and 255, p and 255)
                m[o + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
            }
        }
        b.recycle()
        count++
    }

    fun result(step: Int = 1): Bitmap? {
        if (count == 0) return null
        val ow = w / step; val oh = h / step
        val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        val row = IntArray(ow)
        val s = sum; val m = mx
        for (y in 0 until oh) {
            for (x in 0 until ow) {
                val sx = x * step; val sy = y * step
                row[x] = if (s != null) {
                    val k = (sy * w + sx) * 3
                    (0xFF shl 24) or ((s[k] / count) shl 16) or ((s[k + 1] / count) shl 8) or (s[k + 2] / count)
                } else m!![sy * w + sx]
            }
            out.setPixels(row, 0, ow, 0, y, ow, 1)
        }
        return out
    }
}

/** The camera's own untouched JPEG, kept privately so any photo can be re-rendered with another recipe,
 *  even on phones that can't read RAW. Keeps the newest 300. */
object Originals {
    private fun dir(ctx: Context) = File(ctx.filesDir, "originals").apply { mkdirs() }
    private fun file(ctx: Context, name: String) = File(dir(ctx), "$name.jpg")

    fun save(ctx: Context, name: String, bytes: ByteArray) {
        try { file(ctx, name).writeBytes(bytes); prune(ctx) } catch (e: Exception) { }
    }
    fun get(ctx: Context, name: String): ByteArray? = try { file(ctx, name).takeIf { it.exists() }?.readBytes() } catch (e: Exception) { null }
    fun has(ctx: Context, name: String) = file(ctx, name).exists()
    fun count(ctx: Context) = dir(ctx).listFiles()?.size ?: 0
    fun sizeMb(ctx: Context) = (dir(ctx).listFiles()?.sumOf { it.length() } ?: 0L) / (1024 * 1024)
    fun clear(ctx: Context) { dir(ctx).listFiles()?.forEach { it.delete() } }
    private fun prune(ctx: Context, keep: Int = 300) {
        val fs = dir(ctx).listFiles()?.sortedByDescending { it.lastModified() } ?: return
        fs.drop(keep).forEach { it.delete() }
    }
}
