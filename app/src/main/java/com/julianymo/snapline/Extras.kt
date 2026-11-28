package com.julianymo.snapline

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.Toast
import androidx.exifinterface.media.ExifInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Drive modes as shown on the Drive button and panel. */
object Drive {
    val NAMES = listOf("Single", "Interval", "Multi-exp", "Bracket", "Recipe ×3", "Self-timer")
    val DESCS = listOf("One photo", "Star & light trails", "Layer 2–9 shots", "−1 · 0 · +1 EV", "3 looks, 1 press", "2s / 10s delay")

    fun current(p: Prefs): Int =
        if (p.i("drive", 0) == 0 && p.i("timer", 0) > 0) 5 else p.i("drive", 0).coerceIn(0, 4)

    fun set(p: Prefs, k: Int) {
        if (k == 5) {
            p.setI("drive", 0)
            if (p.i("timer", 0) == 0) p.setI("timer", 2)
        } else {
            p.setI("drive", k); p.setI("timer", 0)
        }
    }

    fun short(p: Prefs): String = when (current(p)) {
        1 -> "Interval"; 2 -> "Multi"; 3 -> "Bracket"; 4 -> "Rcp ×3"
        5 -> "${Opt.TIMERS[p.i("timer", 0).coerceIn(0, 2)]}s"
        else -> "Single"
    }
}

// ───────────────────────── Drive settings screen ─────────────────────────

class DriveActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val done = pill("Done", true, mono = false) { finish() }
        body = screen("Drive mode", done)
        render()
    }

    private fun chips(key: String, def: Int, labels: List<String>) {
        val row = hbox()
        val cur = prefs.i(key, def)
        for (i in labels.indices) {
            val p = pill(labels[i], cur == i) { prefs.setI(key, i); render() }
            p.textSize = 11f
            row.addView(p, lp(0, WRAP, 1f)); p.margin(this, l = 2, r = 2)
        }
        body.addView(row, lp(MATCH, WRAP))
    }

    private fun render() {
        body.removeAllViews()
        body.addView(sectionTitle("Mode"))
        val cur = Drive.current(prefs)
        for (pair in Drive.NAMES.indices.chunked(2)) {
            val line = hbox()
            for (k in pair) {
                val on = k == cur
                val card = vbox().apply {
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = roundBg(if (on) C.AMBER else C.CARD, dp(12).toFloat(), dp(1), if (on) C.AMBER else 0xFF2C2C2E.toInt())
                    setOnClickListener { Drive.set(prefs, k); render() }
                }
                card.addView(label(Drive.NAMES[k], 14f, if (on) C.BG else C.TEXT, bold = true))
                card.addView(label(Drive.DESCS[k], 11f, if (on) 0xFF3A2A0C.toInt() else C.DIM2))
                line.addView(card, lp(0, WRAP, 1f)); card.margin(this, l = 3, r = 3, b = 6)
            }
            body.addView(line, lp(MATCH, WRAP))
        }

        when (cur) {
            1 -> {
                body.addView(sectionTitle("Interval composite"))
                body.addView(label("Every", 12f, C.DIM))
                chips("intSec", 2, Opt.INTERVALS.map { "${it}s" })
                body.addView(label("Shots", 12f, C.DIM).apply { setPadding(0, dp(8), 0, 0) })
                chips("intShots", 2, Opt.INTERVAL_SHOTS.map { it.toString() })
                body.addView(note("Keeps the brightest pixels of every frame, so lights leave trails. Put the phone on a tripod. Press the shutter to start, press again to stop early."))
            }
            2 -> {
                body.addView(sectionTitle("Multi-exposure"))
                body.addView(label("Shots to layer", 12f, C.DIM))
                chips("multiN", 1, Opt.MULTI_SHOTS.map { it.toString() })
                body.addView(note("Earlier shots show faintly on the viewfinder so you can line up the next one. Hold the shutter to cancel."))
            }
            3 -> {
                body.addView(sectionTitle("Exposure bracket"))
                body.addView(note("One press takes 3 photos: normal, 1 stop darker and 1 stop brighter."))
            }
            4 -> {
                body.addView(sectionTitle("Recipe bracket"))
                body.addView(note("One press saves the same photo in 3 recipes: your current one, then your U1–U3 recipes."))
            }
            5 -> {
                body.addView(sectionTitle("Self-timer"))
                chips("timer", 2, listOf("Off", "2s", "10s"))
                body.addView(note("Press the shutter to start the countdown; press again to cancel."))
            }
            else -> body.addView(note("Normal shooting: one photo per press."))
        }
    }

    private fun note(t: String) = label(t, 12f, C.DIM2).apply { setPadding(0, dp(10), 0, 0) }
}

// ───────────────────────── Border editor ─────────────────────────

class BorderEditActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var cfg: BorderCfg
    private lateinit var body: LinearLayout
    private lateinit var preview: ImageView
    private var base: Bitmap? = null
    private var uri: Uri? = null
    private var name: String = ""
    private var recipeName = "Harbor Neg"
    private var exposure = "28mm F1.8 1/250 ISO200"
    private var useNew = false
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Fonts.init(this)
        cfg = BorderCfg.from(prefs.s("borderCfg"))
        useNew = prefs.b("borderOn", false)
        intent.getStringExtra("uri")?.let { uri = Uri.parse(it) }
        name = intent.getStringExtra("name") ?: ""
        val save = pill("Save", true, mono = false) { save() }
        body = screen("Border", save)

        preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = roundBg(0xFF141416.toInt(), dp(12).toFloat())
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        body.addView(preview, lp(MATCH, dp(300)))

        val u = uri
        if (u != null) {
            worker.execute {
                val b = decode(u, 1200)
                readInfo(u)
                ui.post { base = b ?: sample(); build(); update() }
            }
        } else { base = sample(); build(); update() }
    }

    override fun onDestroy() { super.onDestroy(); worker.shutdown() }

    private fun build() {
        while (body.childCount > 1) body.removeViewAt(1)

        body.addView(sectionTitle("Style"))
        val styles = hbox()
        for (i in BorderCfg.STYLES.indices) {
            val p = pill(BorderCfg.STYLES[i], cfg.style == i, mono = false) { cfg.style = i; build(); update() }
            p.textSize = 11f
            styles.addView(p, lp(0, WRAP, 1f)); p.margin(this, l = 2, r = 2)
        }
        body.addView(styles, lp(MATCH, WRAP))

        body.addView(sectionTitle("Colour"))
        val colors = hbox()
        for (i in BorderCfg.COLORS.indices) {
            val c = BorderCfg.COLORS[i]
            val sw = View(this).apply {
                background = roundBg(c, dp(18).toFloat(), dp(if (cfg.color == c) 3 else 1), if (cfg.color == c) C.AMBER else C.LINE)
                contentDescription = BorderCfg.COLOR_NAMES[i]
                setOnClickListener { cfg.color = c; build(); update() }
            }
            colors.addView(sw, lp(dp(38), dp(38))); sw.margin(this, r = 10)
        }
        val custom = label("+", 18f, C.DIM).apply {
            gravity = Gravity.CENTER
            background = roundBg(if (BorderCfg.COLORS.contains(cfg.color)) 0 else cfg.color, dp(18).toFloat(), dp(1), C.LINE)
            contentDescription = "Custom colour"
            setOnClickListener { customColor() }
        }
        colors.addView(custom, lp(dp(38), dp(38)))
        body.addView(colors, lp(MATCH, WRAP))

        body.addView(sectionTitle("Text on border · pick any"))
        val texts = hbox()
        fun t(label: String, on: Boolean, set: (Boolean) -> Unit) {
            val p = pill(label, on, mono = false) { set(!on); build(); update() }
            p.textSize = 11f
            texts.addView(p); p.margin(this, r = 4)
        }
        t("Recipe", cfg.recipe) { cfg.recipe = it }
        t("Settings", cfg.settings) { cfg.settings = it }
        t("Date", cfg.date) { cfg.date = it }
        t("@handle", cfg.showHandle) { cfg.showHandle = it }
        t("VEYRA", cfg.veyra) { cfg.veyra = it }
        body.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(texts) }, lp(MATCH, WRAP))
        body.addView(label("Your name or @handle", 11f, C.DIM2).apply { setPadding(0, dp(8), 0, dp(4)) })
        val handle = EditText(this).apply {
            setText(cfg.handle); setTextColor(C.TEXT); textSize = 14f; setSingleLine(); hint = "@yourname"
            setHintTextColor(C.DIM2)
            background = roundBg(C.CARD, dp(10).toFloat(), dp(1), 0xFF2C2C2E.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { cfg.handle = s?.toString() ?: ""; update() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        body.addView(handle, lp(MATCH, WRAP))

        body.addView(sectionTitle("Size"))
        val sizes = hbox()
        for (i in BorderCfg.SIZES.indices) {
            val p = pill(BorderCfg.SIZES[i], cfg.size == i, mono = false) { cfg.size = i; build(); update() }
            p.textSize = 11f
            sizes.addView(p, lp(0, WRAP, 1f)); p.margin(this, l = 2, r = 2)
        }
        body.addView(sizes, lp(MATCH, WRAP))

        val row = hbox().apply {
            background = roundBg(C.CARD, dp(12).toFloat())
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val txt = vbox()
        txt.addView(label("Use for new photos", 14f))
        txt.addView(label("Every new photo gets this border", 11f, C.DIM2))
        row.addView(txt, lp(0, WRAP, 1f))
        val sw = Switch(this).apply { isChecked = useNew; setOnCheckedChangeListener { _, on -> useNew = on } }
        row.addView(sw)
        body.addView(row, lp(MATCH, WRAP)); row.margin(this, t = 16)

        if (uri != null) {
            val clean = ShotLog(this).get(name.substringBeforeLast('.')) != null && Originals.has(this, name.substringBeforeLast('.'))
            body.addView(label("Save makes a new copy of this photo with the border; the original stays." +
                if (clean) "" else "\nThis photo has no kept original, so if it already has a border the new one goes around it.",
                11f, C.DIM2).apply { setPadding(0, dp(10), 0, 0) })
        }
    }

    private fun update() {
        val b = base ?: return
        val out = try { Stamp.border(b, cfg, cfg.rightText(recipeName, exposure)) } catch (e: Throwable) { b }
        preview.setImageBitmap(out)
    }

    private fun customColor() {
        val input = EditText(this).apply {
            hint = "#RRGGBB"; setText(String.format("#%06X", 0xFFFFFF and cfg.color)); setSingleLine()
        }
        AlertDialog.Builder(this).setTitle("Custom colour").setView(input)
            .setPositiveButton("Use") { _, _ ->
                try { cfg.color = Color.parseColor(input.text.toString().trim()); build(); update() }
                catch (e: Exception) { Toast.makeText(this, "Use a colour like #E8D5B5", Toast.LENGTH_SHORT).show() }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun save() {
        prefs.setS("borderCfg", cfg.toJson())
        prefs.setB("borderOn", useNew)
        val u = uri
        if (u == null) {
            Toast.makeText(this, if (useNew) "Border on for new photos" else "Border saved (off for new photos)", Toast.LENGTH_SHORT).show()
            finish(); return
        }
        Toast.makeText(this, "Saving…", Toast.LENGTH_SHORT).show()
        val c = cfg.copy()
        worker.execute {
            val msg = try {
                val bytes = contentResolver.openInputStream(u)?.use { it.readBytes() }
                val src = fullSource(bytes)
                if (src == null) "Could not open this photo" else {
                    val out = Stamp.border(src, c, c.rightText(recipeName, exposure))
                    val store = RecipeStore(this)
                    val r = store.list.firstOrNull { it.name == recipeName } ?: store.current()
                    val meta = ShotMeta(r, 1f, 0, false, 0, ExifInterface.ORIENTATION_NORMAL)
                    val newName = name.substringBeforeLast('.') + "_border_" + SimpleDateFormat("HHmmss", Locale.US).format(Date())
                    val saved = Pipeline.saveJpeg(this, out, newName, bytes, meta, 95)
                    if (saved != null) "Saved $newName.jpg" else "Could not save"
                }
            } catch (e: OutOfMemoryError) {
                AppLog.add("border save OOM, retrying smaller")
                try {
                    val bytes = contentResolver.openInputStream(u)?.use { it.readBytes() }
                    val small = bytes?.let { Pipeline.decode(it, Pipeline.safePx / 2) }
                    if (small == null) "Not enough memory on this phone" else {
                        val out = Stamp.border(small, c, c.rightText(recipeName, exposure))
                        val r = RecipeStore(this).current()
                        val newName = name.substringBeforeLast('.') + "_border_" + SimpleDateFormat("HHmmss", Locale.US).format(Date())
                        if (Pipeline.saveJpeg(this, out, newName, bytes, ShotMeta(r, 1f, 0, false, 0, ExifInterface.ORIENTATION_NORMAL), 95) != null)
                            "Saved $newName.jpg (smaller size)" else "Could not save"
                    }
                } catch (e2: Throwable) { AppLog.add("border save failed", e2); "Could not save: not enough memory" }
            } catch (e: Throwable) { AppLog.add("border save failed", e); "Could not save: " + (e.message ?: "error") }
            ui.post { Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); finish() }
        }
    }

    /** Full-size picture to put the border on: re-rendered from the kept original (so old borders don't stack), else the photo itself. */
    private fun fullSource(bytes: ByteArray?): Bitmap? {
        val baseName = name.substringBeforeLast('.')
        val log = ShotLog(this).get(baseName)
        val orig = Originals.get(this, baseName)
        if (orig != null && log != null) {
            val store = RecipeStore(this)
            val r = store.list.firstOrNull { it.name == log.optString("recipe") }
            if (r != null) {
                val bmp = Pipeline.decode(orig, Pipeline.bigPx) ?: Pipeline.decode(orig)
                if (bmp != null) {
                    val meta = ShotMeta(r, log.optDouble("cropK", 1.0).toFloat(), log.optInt("ratio", 0),
                        log.optBoolean("flip", false), log.optInt("focal", 0), ExifInterface.ORIENTATION_NORMAL)
                    return Pipeline.render(bmp, Pipeline.degrees(Pipeline.exifOrientation(orig)), meta)
                }
            }
        }
        if (bytes == null) return null
        val b = Pipeline.decode(bytes, Pipeline.bigPx) ?: return null
        val rot = Pipeline.degrees(Pipeline.exifOrientation(bytes))
        if (rot == 0) return b
        val m = android.graphics.Matrix(); m.postRotate(rot.toFloat())
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    private fun decode(u: Uri, maxSide: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
        var ss = 1
        while (maxOf(o.outWidth, o.outHeight) / ss > maxSide) ss *= 2
        val b = contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = ss }) }
        val rot = contentResolver.openInputStream(u)?.use { Pipeline.degrees(Pipeline.exifOrientation(it)) } ?: 0
        if (b != null && rot != 0) {
            val m = android.graphics.Matrix(); m.postRotate(rot.toFloat())
            Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        } else b
    } catch (e: Throwable) { null }

    private fun readInfo(u: Uri) {
        try {
            contentResolver.openInputStream(u)?.use { s ->
                val e = ExifInterface(s)
                e.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)?.removePrefix("Veyra recipe: ")?.let { recipeName = it }
                val parts = mutableListOf<String>()
                e.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)?.let { if (it != "0") parts.add("${it}mm") }
                e.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let { parts.add(String.format(Locale.US, "F%.1f", it)) }
                e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let { parts.add(MainActivity.shutterName((it * 1e9).toLong())) }
                e.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { parts.add("ISO$it") }
                exposure = parts.joinToString(" ")
            }
        } catch (e: Exception) { }
    }

    /** Stand-in scene for the preview when editing the default border from the menu. */
    private fun sample(): Bitmap {
        val w = 900; val h = 600
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint()
        c.drawColor(0xFF2E3236.toInt())
        p.color = 0xFF3A3F44.toInt(); c.drawRect(0f, h * 0.6f, w.toFloat(), h.toFloat(), p)
        p.color = 0xFF4A5056.toInt(); c.drawRect(w * 0.12f, h * 0.22f, w * 0.34f, h.toFloat(), p)
        p.color = 0xFF424850.toInt(); c.drawRect(w * 0.58f, h * 0.1f, w * 0.88f, h.toFloat(), p)
        p.color = 0x29C9A27A; c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        return b
    }
}
