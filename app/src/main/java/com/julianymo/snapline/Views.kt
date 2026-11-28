package com.julianymo.snapline

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Keeps its children at a fixed aspect ratio (width / height), centred in the space it gets. */
class AspectFrame(ctx: Context, aspectInit: Float) : FrameLayout(ctx) {
    var aspect: Float = aspectInit
        set(v) { if (v > 0f && Math.abs(v - field) > 0.001f) { field = v; requestLayout() } }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        var cw = w
        var ch = (w / aspect).toInt()
        if (h > 0 && ch > h) { ch = h; cw = (h * aspect).toInt() }
        super.onMeasure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY))
    }
}

/** Frame lines, black surround, grid, electronic level and the AF box, drawn over the viewfinder. */
class OverlayView(ctx: Context) : View(ctx) {
    var frame = RectF()
    var grid = true
    var level = true
    var roll = 0f
    var afPoint: PointF? = null

    private val mask = Paint().apply { color = Color.BLACK }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.AMBER; style = Paint.Style.STROKE; strokeWidth = ctx.dp(1.5f).toFloat()
    }
    // Grid: a soft dark line under a brighter white one, so it shows on both bright and dark scenes.
    private val gridShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x73000000; strokeWidth = ctx.dp(3f).toFloat() }
    private val gridP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt(); strokeWidth = ctx.dp(1.5f).toFloat() }
    private val levelP = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = ctx.dp(2).toFloat(); style = Paint.Style.STROKE }
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = ctx.dp(10).toFloat(); typeface = Typeface.MONOSPACE }
    private val afP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.GREEN; style = Paint.Style.STROKE; strokeWidth = ctx.dp(2).toFloat() }

    override fun onDraw(c: Canvas) {
        val f = frame
        if (f.width() <= 0f) return
        if (grid) {
            for (i in 1..2) {
                val x = f.left + f.width() * i / 3f
                val y = f.top + f.height() * i / 3f
                c.drawLine(x, f.top, x, f.bottom, gridShadow)
                c.drawLine(f.left, y, f.right, y, gridShadow)
                c.drawLine(x, f.top, x, f.bottom, gridP)
                c.drawLine(f.left, y, f.right, y, gridP)
            }
        }
        val w = width.toFloat(); val h = height.toFloat()
        c.drawRect(0f, 0f, w, f.top, mask)
        c.drawRect(0f, f.bottom, w, h, mask)
        c.drawRect(0f, f.top, f.left, f.bottom, mask)
        c.drawRect(f.right, f.top, w, f.bottom, mask)
        c.drawRect(f, border)

        if (level) {
            val ok = abs(roll) < 1f
            val col = if (ok) C.GREEN else C.TEXT
            levelP.color = col; textP.color = col
            val cx = f.centerX(); val cy = f.centerY()
            val r = context.dp(75).toFloat(); val gap = context.dp(12).toFloat()
            c.save()
            c.rotate(roll, cx, cy)
            c.drawLine(cx - r, cy, cx - gap, cy, levelP)
            c.drawLine(cx + gap, cy, cx + r, cy, levelP)
            c.drawCircle(cx, cy, context.dp(3).toFloat(), levelP)
            c.restore()
            c.drawText(String.format(java.util.Locale.US, "%+.1f°", roll), cx - context.dp(18), cy + context.dp(20), textP)
        }
        afPoint?.let {
            val s = context.dp(33).toFloat()
            c.drawRoundRect(RectF(it.x - s, it.y - s, it.x + s, it.y + s), 6f, 6f, afP)
        }
    }
}

/** Focal-length ruler: every real lens as a tall mark, crops as short marks, amber pointer on the current one. */
class RulerView(ctx: Context) : View(ctx) {
    var stops: List<Pair<Int, Boolean>> = emptyList()
        set(v) { field = v; invalidate() }
    var current = 28
        set(v) { field = v; invalidate() }
    var onPick: ((Int) -> Unit)? = null

    private val line = Paint().apply { color = C.LINE; strokeWidth = ctx.dp(2).toFloat() }
    private val tick = Paint().apply { strokeWidth = ctx.dp(2).toFloat() }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textAlign = Paint.Align.CENTER }
    private val tri = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.AMBER }
    private val pad get() = context.dp(22).toFloat()

    private fun lo() = stops.minOfOrNull { it.first }?.toFloat() ?: 10f
    private fun hi() = max(stops.maxOfOrNull { it.first }?.toFloat() ?: 50f, 50f)
    private fun xOf(f: Int): Float {
        val a = ln(lo()); val b = ln(hi())
        val t = if (b - a < 0.001f) 0.5f else (ln(f.toFloat()) - a) / (b - a)
        return pad + t * (width - 2 * pad)
    }

    override fun onDraw(c: Canvas) {
        if (stops.isEmpty()) return
        val y = height * 0.62f
        c.drawLine(pad, y, width - pad, y, line)
        for ((f, isLens) in stops) {
            val x = xOf(f)
            val on = f == current
            tick.color = if (on) C.AMBER else if (isLens) C.TEXT else 0xFF6E6E6E.toInt()
            val th = context.dp(if (isLens) 12 else 7).toFloat()
            c.drawLine(x, y - th, x, y, tick)
            text.color = tick.color
            text.textSize = context.dp(if (isLens) 11 else 10).toFloat()
            text.isFakeBoldText = isLens || on
            c.drawText(f.toString(), x, y - th - context.dp(4), text)
        }
        val cx = xOf(current)
        val p = Path()
        val s = context.dp(5).toFloat()
        p.moveTo(cx, y + context.dp(3)); p.lineTo(cx - s, y + context.dp(3) + s * 1.4f); p.lineTo(cx + s, y + context.dp(3) + s * 1.4f); p.close()
        c.drawPath(p, tri)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            val best = stops.minByOrNull { abs(xOf(it.first) - e.x) }
            if (best != null) onPick?.invoke(best.first)
        }
        return true
    }
}

/** Round white shutter button. */
class ShutterButton(ctx: Context) : View(ctx) {
    var recording = false
        set(v) { field = v; invalidate() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.TEXT; style = Paint.Style.STROKE; strokeWidth = ctx.dp(4).toFloat() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.TEXT }
    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = min(cx, cy) - context.dp(3)
        c.drawCircle(cx, cy, r, ring)
        fill.color = if (recording) C.RED else if (isPressed) 0xFFBDBDBD.toInt() else C.TEXT
        if (recording) {
            val s = r * 0.45f
            c.drawRoundRect(RectF(cx - s, cy - s, cx + s, cy + s), 8f, 8f, fill)
        } else c.drawCircle(cx, cy, r - context.dp(8), fill)
    }
    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }
}

/** Little 2×2 colour swatch of a recipe. */
class SwatchView(ctx: Context, var colors: IntArray) : View(ctx) {
    private val p = Paint()
    override fun onDraw(c: Canvas) {
        val w = width / 2f; val h = height / 2f
        for (i in 0..3) {
            p.color = colors[i]
            val x = (i % 2) * w; val y = (i / 2) * h
            c.drawRect(x, y, x + w, y + h, p)
        }
    }
}
