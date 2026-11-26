package com.julianymo.snapline

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

val BASES = listOf(
    "Standard", "Vivid", "Monotone", "Soft Mono", "Hard Mono", "Hi-Con B&W",
    "Positive Film", "Negative Film", "Bleach Bypass", "Retro", "Cross Process", "HDR Tone"
)
val TONINGS = listOf("None", "Sepia", "Blue", "Green", "Purple")

data class Recipe(
    var id: String,
    var name: String,
    var base: Int = 0,
    var sat: Int = 0,
    var hue: Int = 0,
    var key: Int = 0,
    var contrast: Int = 0,
    var hiCon: Int = 0,
    var shCon: Int = 0,
    var shading: Int = 0,
    var grain: Int = 0,
    var toning: Int = 0,
    var wbA: Int = 0,
    var wbG: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("base", base).put("sat", sat).put("hue", hue)
        .put("key", key).put("contrast", contrast).put("hiCon", hiCon).put("shCon", shCon)
        .put("shading", shading).put("grain", grain).put("toning", toning).put("wbA", wbA).put("wbG", wbG)

    fun isMono() = base in 2..5

    fun shareCode(): String {
        val o = toJson(); o.remove("id")
        return "VEYRA:" + Base64.encodeToString(o.toString().toByteArray(), Base64.NO_WRAP)
    }

    companion object {
        fun fromJson(o: JSONObject) = Recipe(
            o.optString("id", newId()), o.optString("name", "Recipe"), o.optInt("base"), o.optInt("sat"),
            o.optInt("hue"), o.optInt("key"), o.optInt("contrast"), o.optInt("hiCon"), o.optInt("shCon"),
            o.optInt("shading"), o.optInt("grain"), o.optInt("toning"), o.optInt("wbA"), o.optInt("wbG")
        )

        fun newId() = "r" + System.currentTimeMillis().toString(36) + (Math.random() * 1000).toInt()

        fun fromCode(code: String): Recipe? = try {
            val raw = code.trim().removePrefix("SNAPLINE:").removePrefix("VEYRA:")
            val o = JSONObject(String(Base64.decode(raw, Base64.DEFAULT)))
            fromJson(o).also { it.id = newId() }
        } catch (e: Exception) { null }
    }
}

class RecipeStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("recipes", Context.MODE_PRIVATE)
    val list = mutableListOf<Recipe>()

    init { load() }

    fun load() {
        list.clear()
        val js = sp.getString("list", null)
        if (js == null) {
            list.addAll(defaults()); save()
            setSlot(1, list[0].id); setSlot(2, list[1].id)
        } else {
            try {
                val arr = JSONArray(js)
                for (i in 0 until arr.length()) list.add(Recipe.fromJson(arr.getJSONObject(i)))
            } catch (e: Exception) { list.addAll(defaults()) }
            if (list.isEmpty()) list.addAll(defaults())
        }
    }

    fun save() {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        sp.edit().putString("list", arr.toString()).apply()
    }

    var currentId: String
        get() = sp.getString("current", null) ?: list.first().id
        set(v) { sp.edit().putString("current", v).apply() }

    fun current(): Recipe = byId(currentId) ?: list.first()
    fun byId(id: String?): Recipe? = list.firstOrNull { it.id == id }
    fun slot(i: Int): String? = sp.getString("slot$i", null)
    fun setSlot(i: Int, id: String?) { sp.edit().putString("slot$i", id).apply() }
    fun slotOf(id: String): Int = (1..3).firstOrNull { slot(it) == id } ?: 0

    fun upsert(r: Recipe) {
        val i = list.indexOfFirst { it.id == r.id }
        if (i >= 0) list[i] = r else list.add(r)
        save()
    }

    fun delete(id: String) {
        if (list.size <= 1) return
        list.removeAll { it.id == id }
        for (s in 1..3) if (slot(s) == id) setSlot(s, null)
        if (currentId == id) currentId = list.first().id
        save()
    }

    private fun defaults() = listOf(
        Recipe("harbor", "Harbor Neg", base = 7, sat = -1, key = 0, contrast = -1, hiCon = -2, shCon = 1, shading = 1, grain = 1, wbA = 2, wbG = 1),
        Recipe("night", "Night Grain", base = 5, contrast = 1, shading = 2, grain = 3),
        Recipe("summer", "Summer Slide", base = 6, sat = 2, contrast = 1, wbA = 1),
        Recipe("market", "Faded Market", base = 9, key = -1, contrast = -1, grain = 1, shading = 1),
        Recipe("teal", "Teal Bypass", base = 8, hue = -1, contrast = 1, wbA = -2),
        Recipe("std", "Standard", base = 0),
    )
}

/** The colour science of a recipe. Used to build a LUT that drives both the live preview and the saved photo. */
object Look {
    private fun curve(x: Float, con: Float, hi: Float, sh: Float, lift: Float): Float {
        var v = x.coerceIn(0f, 1.5f)
        v = 0.5f + (v - 0.5f) * (1f + con)
        v = if (v > 0.5f) 0.5f + (v - 0.5f) * (1f + hi) else 0.5f - (0.5f - v) * (1f + sh)
        v = v.coerceIn(0f, 1f)
        return lift + v * (1f - lift)
    }

    fun apply(r0: Float, g0: Float, b0: Float, rc: Recipe, out: FloatArray) {
        var r = r0 * (1f + 0.035f * rc.wbA)
        var g = g0 * (1f - 0.03f * rc.wbG)
        var b = b0 * (1f - 0.035f * rc.wbA)
        val gain = 2f.pow(rc.key * 0.17f)
        r *= gain; g *= gain; b *= gain

        var sat = 1f + rc.sat * 0.12f
        var con = rc.contrast * 0.08f
        var hi = rc.hiCon * 0.08f
        var sh = rc.shCon * 0.08f
        var lift = 0f
        var mono = false
        var tr = 1f; var tg = 1f; var tb = 1f
        var sr = 0f; var sg = 0f; var sb = 0f
        when (rc.base) {
            1 -> { sat += 0.35f; con += 0.15f }
            2 -> { mono = true }
            3 -> { mono = true; con -= 0.18f; lift = 0.05f }
            4 -> { mono = true; con += 0.3f }
            5 -> { mono = true; con += 0.6f; sh += 0.2f }
            6 -> { sat += 0.22f; con += 0.12f; tr = 1.03f; tb = 0.97f }
            7 -> { sat -= 0.15f; con -= 0.08f; lift = 0.04f; sr = -0.01f; sg = 0.01f; sb = 0.03f; tr = 1.04f; tg = 1.01f; tb = 0.94f }
            8 -> { sat -= 0.55f; con += 0.3f }
            9 -> { sat -= 0.3f; lift = 0.07f; tr = 1.06f; tb = 0.86f; con -= 0.05f }
            10 -> { sat += 0.2f; sr = -0.02f; sb = 0.06f; tr = 1.04f; tg = 1.06f; tb = 0.85f; con += 0.1f }
            11 -> { sat += 0.1f; con -= 0.2f; hi -= 0.25f; sh -= 0.25f }
        }

        if (rc.hue != 0 && !mono) {
            val a = rc.hue * 6f * PI.toFloat() / 180f
            val ca = cos(a); val sa = sin(a)
            val y = 0.299f * r + 0.587f * g + 0.114f * b
            val i = 0.596f * r - 0.274f * g - 0.322f * b
            val q = 0.211f * r - 0.523f * g + 0.312f * b
            val i2 = i * ca - q * sa
            val q2 = i * sa + q * ca
            r = y + 0.956f * i2 + 0.621f * q2
            g = y - 0.272f * i2 - 0.647f * q2
            b = y - 1.106f * i2 + 1.703f * q2
        }

        val l = 0.299f * r + 0.587f * g + 0.114f * b
        if (mono) { r = l; g = l; b = l } else {
            sat = sat.coerceAtLeast(0f)
            r = l + (r - l) * sat; g = l + (g - l) * sat; b = l + (b - l) * sat
        }
        r = curve(r, con, hi, sh, lift)
        g = curve(g, con, hi, sh, lift)
        b = curve(b, con, hi, sh, lift)

        if (mono) when (rc.toning) {
            1 -> { r *= 1.07f; b *= 0.86f }
            2 -> { r *= 0.9f; b *= 1.1f }
            3 -> { r *= 0.94f; g *= 1.04f; b *= 0.94f }
            4 -> { r *= 1.04f; g *= 0.92f; b *= 1.06f }
        }
        val y = (0.299f * r + 0.587f * g + 0.114f * b).coerceIn(0f, 1f)
        r = r * (1f + (tr - 1f) * y) + sr * (1f - y)
        g = g * (1f + (tg - 1f) * y) + sg * (1f - y)
        b = b * (1f + (tb - 1f) * y) + sb * (1f - y)
        out[0] = r.coerceIn(0f, 1f); out[1] = g.coerceIn(0f, 1f); out[2] = b.coerceIn(0f, 1f)
    }

    /** Four colours run through the recipe, for the little swatches. */
    fun swatches(rc: Recipe): IntArray {
        val src = arrayOf(
            floatArrayOf(0.85f, 0.55f, 0.35f), floatArrayOf(0.25f, 0.45f, 0.62f),
            floatArrayOf(0.9f, 0.85f, 0.75f), floatArrayOf(0.15f, 0.2f, 0.22f)
        )
        val o = FloatArray(3)
        return IntArray(4) { i ->
            apply(src[i][0], src[i][1], src[i][2], rc, o)
            (0xFF shl 24) or ((o[0] * 255).toInt() shl 16) or ((o[1] * 255).toInt() shl 8) or (o[2] * 255).toInt()
        }
    }
}

class Lut(val n: Int, val data: FloatArray) {
    companion object {
        fun build(rc: Recipe, n: Int = 33): Lut {
            val d = FloatArray(n * n * n * 3)
            val o = FloatArray(3)
            val m = (n - 1).toFloat()
            for (bi in 0 until n) for (gi in 0 until n) for (ri in 0 until n) {
                Look.apply(ri / m, gi / m, bi / m, rc, o)
                val k = ((bi * n + gi) * n + ri) * 3
                d[k] = o[0]; d[k + 1] = o[1]; d[k + 2] = o[2]
            }
            return Lut(n, d)
        }
    }

    /** 2D atlas for OpenGL ES 2: width n*n (blue slices side by side), height n. */
    fun atlas(): ByteBuffer {
        val w = n * n
        val buf = ByteBuffer.allocateDirect(w * n * 4).order(ByteOrder.nativeOrder())
        for (gi in 0 until n) for (bi in 0 until n) for (ri in 0 until n) {
            val k = ((bi * n + gi) * n + ri) * 3
            buf.put((data[k] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte())
            buf.put((data[k + 1] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte())
            buf.put((data[k + 2] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte())
            buf.put(255.toByte())
        }
        buf.position(0)
        return buf
    }

    fun map(r: Float, g: Float, b: Float, o: FloatArray) {
        val m = n - 1
        val fr = r.coerceIn(0f, 1f) * m; val fg = g.coerceIn(0f, 1f) * m; val fb = b.coerceIn(0f, 1f) * m
        val r0 = fr.toInt().coerceAtMost(m - 1); val g0 = fg.toInt().coerceAtMost(m - 1); val b0 = fb.toInt().coerceAtMost(m - 1)
        val dr = fr - r0; val dg = fg - g0; val db = fb - b0
        val sR = 3; val sG = n * 3; val sB = n * n * 3
        val base = (b0 * n * n + g0 * n + r0) * 3
        for (c in 0..2) {
            val p = base + c
            val c00 = data[p] + (data[p + sR] - data[p]) * dr
            val c10 = data[p + sG] + (data[p + sG + sR] - data[p + sG]) * dr
            val c01 = data[p + sB] + (data[p + sB + sR] - data[p + sB]) * dr
            val c11 = data[p + sB + sG] + (data[p + sB + sG + sR] - data[p + sB + sG]) * dr
            val c0 = c00 + (c10 - c00) * dg
            val c1 = c01 + (c11 - c01) * dg
            o[c] = c0 + (c1 - c0) * db
        }
    }
}

/** Applies a recipe to a full-size photo on all CPU cores. */
object Processor {
    fun apply(bmp: Bitmap, rc: Recipe, lut: Lut) {
        val w = bmp.width; val h = bmp.height
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val shade = rc.shading * 0.09f
        val grain = rc.grain * 0.035f
        val cx = w / 2f; val cy = h / 2f
        val inv = 1f / (cx * cx + cy * cy)
        val workers = (0 until threads).map { t ->
            Thread {
                val row = IntArray(w)
                val o = FloatArray(3)
                val rnd = java.util.Random(77L + t)
                var y = t
                while (y < h) {
                    synchronized(bmp) { bmp.getPixels(row, 0, w, 0, y, w, 1) }
                    val dy = (y - cy) * (y - cy)
                    for (x in 0 until w) {
                        val c = row[x]
                        lut.map(((c shr 16) and 255) / 255f, ((c shr 8) and 255) / 255f, (c and 255) / 255f, o)
                        var r = o[0]; var g = o[1]; var b = o[2]
                        if (shade != 0f) {
                            val d2 = ((x - cx) * (x - cx) + dy) * inv
                            val f = 1f - shade * d2 * 1.6f
                            r *= f; g *= f; b *= f
                        }
                        if (grain > 0f) {
                            val nz = (rnd.nextFloat() - 0.5f) * grain * 2f
                            r += nz; g += nz; b += nz
                        }
                        row[x] = (0xFF shl 24) or (c255(r) shl 16) or (c255(g) shl 8) or c255(b)
                    }
                    synchronized(bmp) { bmp.setPixels(row, 0, w, 0, y, w, 1) }
                    y += threads
                }
            }.apply { start() }
        }
        workers.forEach { it.join() }
    }

    private fun c255(v: Float): Int = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
}
