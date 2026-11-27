package com.julianymo.snapline

import android.content.Context
import org.json.JSONObject

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("snapline", Context.MODE_PRIVATE)

    fun i(k: String, d: Int): Int = sp.getInt(k, d)
    fun setI(k: String, v: Int) = sp.edit().putInt(k, v).apply()
    fun b(k: String, d: Boolean): Boolean = sp.getBoolean(k, d)
    fun setB(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    fun f(k: String, d: Float): Float = sp.getFloat(k, d)
    fun setF(k: String, v: Float) = sp.edit().putFloat(k, v).apply()
    fun s(k: String): String? = sp.getString(k, null)
    fun setS(k: String, v: String?) = sp.edit().putString(k, v).apply()
}

/** Option lists shared by the menu and the camera. */
object Opt {
    val RATIOS = listOf(intArrayOf(3, 2), intArrayOf(4, 3), intArrayOf(1, 1), intArrayOf(16, 9))
    val RATIO_NAMES = listOf("3:2", "4:3", "1:1", "16:9")
    val ND_STOPS = listOf(0, 2, 3, 4, 6)
    val DRIVES = listOf("Single", "Interval composite", "Multi-exposure", "Exposure bracket", "Recipe bracket")
    val METERS = listOf("Multi", "Centre-weighted", "Spot", "Highlight-weighted")
    val METER_TAGS = listOf("", " · CTR", " · SPOT", " · HL")
    val TIMERS = listOf(0, 2, 10)
    val BORDERS = listOf("Off", "White", "Black", "Film")
    val BOKEH_F = listOf(0f, 1.4f, 2f, 2.8f, 4f, 5.6f, 8f)
    val INTERVALS = listOf(2, 5, 10, 30, 60)
    val INTERVAL_SHOTS = listOf(10, 30, 60, 120, 240, 600)
    val MULTI_SHOTS = listOf(2, 3, 4, 5, 6, 7, 8, 9)
    val PEAK_COLORS = listOf("Green", "Red", "Blue", "White")
    val PEAK_RGB = listOf(
        floatArrayOf(0.23f, 0.89f, 0.48f), floatArrayOf(1f, 0.25f, 0.25f),
        floatArrayOf(0.3f, 0.55f, 1f), floatArrayOf(1f, 1f, 1f)
    )
    val SNAP_M = listOf(1f, 1.5f, 2f, 2.5f, 5f, 0f)
    fun snapName(m: Float) = if (m <= 0f) "∞" else String.format(java.util.Locale.US, "%.1fm", m)
}

/** Remembers how each photo was shot, so its RAW can be re-rendered with another recipe. */
class ShotLog(ctx: Context) {
    private val sp = ctx.getSharedPreferences("shotlog", Context.MODE_PRIVATE)
    fun put(name: String, m: ShotMeta) {
        val o = JSONObject().put("cropK", m.cropK.toDouble()).put("ratio", m.ratio).put("flip", m.flip)
            .put("recipe", m.recipe.name).put("focal", m.focal).put("dngOri", m.dngOrientation)
        sp.edit().putString(name, o.toString()).apply()
    }
    fun get(name: String): JSONObject? = sp.getString(name, null)?.let { try { JSONObject(it) } catch (e: Exception) { null } }
}
