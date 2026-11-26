package com.julianymo.snapline

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

object C {
    const val BG = 0xFF0B0B0C.toInt()
    const val CARD = 0xFF161618.toInt()
    const val CARD2 = 0xFF1C1C1E.toInt()
    const val LINE = 0xFF3A3A3C.toInt()
    const val TEXT = 0xFFEDEDED.toInt()
    const val DIM = 0xFFA8A8A8.toInt()
    const val DIM2 = 0xFF8E8E8E.toInt()
    const val AMBER = 0xFFE8A33D.toInt()
    const val GREEN = 0xFF3BE37A.toInt()
    const val RED = 0xFFFF8A80.toInt()
}

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dp(v: Int): Int = dp(v.toFloat())

fun roundBg(fill: Int, radius: Float, strokeW: Int = 0, strokeColor: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radius
        if (strokeW > 0) setStroke(strokeW, strokeColor)
    }

fun Context.label(s: String, size: Float = 13f, color: Int = C.TEXT, mono: Boolean = false, bold: Boolean = false): TextView =
    TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        val base = if (mono) Typeface.MONOSPACE else Typeface.DEFAULT
        typeface = Typeface.create(base, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

/** Rounded pill button. */
fun Context.pill(s: String, on: Boolean, mono: Boolean = true, onClick: () -> Unit): TextView =
    label(s, 12f, if (on) C.BG else C.TEXT, mono, on).apply {
        gravity = Gravity.CENTER
        minWidth = dp(44)
        minHeight = dp(36)
        setPadding(dp(12), 0, dp(12), 0)
        background = roundBg(if (on) C.AMBER else 0, dp(18).toFloat(), dp(1), if (on) C.AMBER else C.LINE)
        setOnClickListener { onClick() }
    }

fun Context.vbox(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.hbox(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

fun lp(w: Int, h: Int, weight: Float = 0f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(w, h, weight)

fun View.margin(ctx: Context, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) {
    val p = layoutParams as? ViewGroup.MarginLayoutParams ?: return
    p.setMargins(ctx.dp(l), ctx.dp(t), ctx.dp(r), ctx.dp(b))
    layoutParams = p
}

fun Context.spacer(): View = View(this).apply { layoutParams = lp(0, 1, 1f) }

/** Standard screen: header with back button + scrolling body. Returns the body. */
fun Activity.screen(title: String, right: View? = null): LinearLayout {
    val root = vbox().apply { setBackgroundColor(C.BG) }
    val header = hbox().apply { setPadding(dp(8), dp(10), dp(12), dp(6)) }
    val back = label("‹", 30f, C.TEXT).apply {
        gravity = Gravity.CENTER
        contentDescription = "Back"
        setOnClickListener { finish() }
    }
    header.addView(back, lp(dp(44), dp(44)))
    header.addView(label(title, 19f, C.TEXT, bold = true), lp(0, WRAP, 1f))
    if (right != null) header.addView(right)
    root.addView(header, lp(MATCH, WRAP))
    val scroll = ScrollView(this)
    val body = vbox().apply { setPadding(dp(18), dp(4), dp(18), dp(24)) }
    scroll.addView(body, ViewGroup.LayoutParams(MATCH, WRAP))
    root.addView(scroll, lp(MATCH, 0, 1f))
    setContentView(root)
    return body
}

fun Context.sectionTitle(s: String): TextView = label(s.uppercase(), 11f, C.DIM).apply {
    letterSpacing = 0.08f
    setPadding(0, dp(16), 0, dp(6))
}

/** Settings-style row: key on the left, value on the right. */
fun Context.row(key: String, value: String, highlight: Boolean = false, onClick: (() -> Unit)? = null): LinearLayout =
    hbox().apply {
        minimumHeight = dp(46)
        setPadding(dp(12), 0, dp(12), 0)
        background = roundBg(C.CARD, 0f)
        addView(label(key, 14f), lp(0, WRAP, 1f))
        addView(label(value, 13f, if (highlight) C.AMBER else C.DIM, mono = true).apply { tag = "value" })
        if (onClick != null) setOnClickListener { onClick() }
    }
