package com.julianymo.snapline

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

// ───────────────────────── First launch: what this phone can do ─────────────────────────

class SetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = screen("Your phone's cameras")
        val lenses = LensScanner.scan(this)
        body.addView(label("VEYRA", 12f, C.AMBER, mono = true, bold = true).apply { letterSpacing = 0.1f })
        body.addView(label("We checked every lens and feature so the app can use them all at full quality.", 13f, C.DIM).apply { setPadding(0, dp(6), 0, 0) })
        body.addView(sectionTitle("Found ${lenses.size} camera" + if (lenses.size == 1) "" else "s"))
        for (l in lenses) {
            val row = hbox().apply {
                background = roundBg(C.CARD, dp(12).toFloat())
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            row.addView(label(l.zoom, 12f, C.AMBER, mono = true, bold = true).apply {
                gravity = Gravity.CENTER
                background = roundBg(0, dp(22).toFloat(), dp(2), C.AMBER)
            }, lp(dp(44), dp(44)))
            val info = vbox().apply { setPadding(dp(12), 0, 0, 0) }
            info.addView(label(l.name, 14f, bold = true))
            val ap = if (l.apertures.isNotEmpty()) String.format(Locale.US, "F%.1f", l.apertures[0]) else "F?"
            info.addView(label("${l.maxMp}MP · $ap" + (if (l.ois) " · OIS" else "") + (if (l.rawOk) " · RAW ✓" else " · no RAW"), 11f, C.DIM, mono = true))
            row.addView(info, lp(0, WRAP, 1f))
            row.addView(label("${l.eq}mm", 16f, mono = true, bold = true))
            body.addView(row, lp(MATCH, WRAP)); row.margin(this, b = 8)
        }
        if (lenses.isEmpty()) body.addView(label("No back camera could be read on this phone.", 13f, C.RED))

        body.addView(sectionTitle("Features"))
        val anyRaw = lenses.any { it.rawOk }
        val anyManual = lenses.any { it.manualOk }
        val anyFocus = lenses.any { it.minFocus > 0f }
        val realAp = lenses.any { it.apertures.size > 1 }
        val maxMp = lenses.maxOfOrNull { it.maxMp } ?: 0
        val feats = listOf(
            "RAW (DNG)" to anyRaw, "Full ${maxMp}MP sensor" to (maxMp > 0), "Manual shutter / ISO" to anyManual,
            "Manual focus" to anyFocus, "Optical stabilisation" to lenses.any { it.ois },
            "Real aperture" to realAp, "Multiple lenses" to (lenses.size > 1), "Volume-key shutter" to true,
        )
        for (pair in feats.chunked(2)) {
            val line = hbox()
            for ((k, ok) in pair) {
                val cell = hbox().apply {
                    background = roundBg(C.CARD, dp(10).toFloat())
                    setPadding(dp(10), dp(9), dp(10), dp(9))
                }
                cell.addView(label(if (ok) "✓" else "–", 12f, if (ok) C.BG else C.DIM, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = roundBg(if (ok) C.GREEN else C.LINE, dp(9).toFloat())
                }, lp(dp(18), dp(18)))
                cell.addView(label(k, 12f, if (ok) C.TEXT else C.DIM2).apply { setPadding(dp(8), 0, 0, 0) })
                line.addView(cell, lp(0, WRAP, 1f)); cell.margin(this, r = 4, l = 4)
            }
            body.addView(line, lp(MATCH, WRAP)); line.margin(this, b = 8)
        }
        body.addView(label("Grey items aren't supported on this phone, so the app hides or imitates those controls. " +
            "Some phone makers keep certain lenses only for their own camera app.", 11f, C.DIM2).apply { setPadding(0, dp(8), 0, dp(16)) })
        val start = label("Start shooting", 15f, C.BG, bold = true).apply {
            gravity = Gravity.CENTER
            background = roundBg(C.AMBER, dp(14).toFloat())
            setOnClickListener { Prefs(this@SetupActivity).setB("setupDone", true); finish() }
        }
        body.addView(start, lp(MATCH, dp(52)))
    }

    override fun onBackPressed() {
        Prefs(this).setB("setupDone", true)
        super.onBackPressed()
    }
}

// ───────────────────────── Recipe library ─────────────────────────

class RecipesActivity : Activity() {
    private lateinit var store: RecipeStore
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = RecipeStore(this)
        val right = hbox()
        right.addView(pill("Import", false, mono = false) { importDialog() })
        val add = pill("+ New", true, mono = false) {
            startActivity(Intent(this, RecipeEditActivity::class.java))
        }
        right.addView(add); add.margin(this, l = 6)
        body = screen("Recipes", right)
    }

    override fun onResume() {
        super.onResume()
        store.load()
        render()
    }

    private fun render() {
        body.removeAllViews()
        body.addView(sectionTitle("User modes"))
        val slots = hbox()
        for (i in 1..3) {
            val r = store.byId(store.slot(i))
            val cell = vbox().apply {
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = roundBg(C.CARD, dp(10).toFloat(), dp(1), if (r != null && r.id == store.currentId) C.AMBER else C.LINE)
                setOnClickListener { if (r != null) { store.currentId = r.id; finish() } }
            }
            cell.addView(label("U$i", 12f, C.AMBER, mono = true))
            cell.addView(label(r?.name ?: "Empty", 12f, if (r == null) C.DIM2 else C.TEXT).apply { maxLines = 1 })
            slots.addView(cell, lp(0, WRAP, 1f)); cell.margin(this, l = 3, r = 3)
        }
        body.addView(slots, lp(MATCH, WRAP))
        body.addView(sectionTitle("Library · ${store.list.size} · tap to use, ✎ to edit, hold to share"))
        for (r in store.list) {
            val row = hbox().apply {
                background = roundBg(C.CARD, dp(12).toFloat(), dp(1), if (r.id == store.currentId) C.AMBER else 0)
                setPadding(dp(10), dp(10), dp(4), dp(10))
                setOnClickListener { store.currentId = r.id; finish() }
                setOnLongClickListener { share(r); true }
            }
            row.addView(SwatchView(this, Look.swatches(r)), lp(dp(52), dp(52)))
            val info = vbox().apply { setPadding(dp(12), 0, 0, 0) }
            val slot = store.slotOf(r.id)
            info.addView(label(r.name + if (slot > 0) "  U$slot" else "", 14f, bold = true))
            info.addView(label(BASES[r.base], 11f, C.DIM, mono = true))
            info.addView(label(summary(r), 11f, C.DIM2))
            row.addView(info, lp(0, WRAP, 1f))
            row.addView(label("✎", 18f, C.TEXT).apply {
                gravity = Gravity.CENTER
                contentDescription = "Edit ${r.name}"
                setOnClickListener { startActivity(Intent(this@RecipesActivity, RecipeEditActivity::class.java).putExtra("id", r.id)) }
            }, lp(dp(44), dp(44)))
            body.addView(row, lp(MATCH, WRAP)); row.margin(this, b = 8)
        }
    }

    private fun summary(r: Recipe): String {
        val parts = mutableListOf<String>()
        fun add(n: String, v: Int) { if (v != 0) parts.add(n + (if (v > 0) " +$v" else " $v")) }
        add("Sat", r.sat); add("Hue", r.hue); add("Key", r.key); add("Con", r.contrast)
        add("Shading", r.shading); if (r.grain > 0) parts.add("Grain ${r.grain}")
        if (r.wbA != 0 || r.wbG != 0) parts.add("WB A${r.wbA} G${r.wbG}")
        return if (parts.isEmpty()) "Default settings" else parts.joinToString(" · ")
    }

    /** QR code on screen (friends scan it or screenshot it), plus save / share. */
    private fun share(r: Recipe) {
        val code = r.shareCode()
        val qr = try { Qr.encode(code, 720) } catch (e: Exception) { null }
        if (qr == null) { shareText(r); return }
        val iv = android.widget.ImageView(this).apply {
            setImageBitmap(qr); setPadding(dp(16), dp(16), dp(16), dp(16)); setBackgroundColor(Color.WHITE)
            adjustViewBounds = true
        }
        AlertDialog.Builder(this)
            .setTitle(r.name)
            .setView(iv)
            .setPositiveButton("Share code") { _, _ -> shareText(r) }
            .setNeutralButton("Save QR image") { _, _ ->
                val uri = Store.insert(this, "recipe_" + r.name.replace(Regex("[^A-Za-z0-9]"), "") + ".png", "image/png") { os ->
                    qr.compress(Bitmap.CompressFormat.PNG, 100, os)
                }
                Toast.makeText(this, if (uri != null) "QR saved to DCIM/Veyra" else "Could not save", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun shareText(r: Recipe) {
        val code = r.shareCode()
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Veyra recipe", code))
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Veyra recipe \"${r.name}\"\n$code")
        }, "Share recipe"))
    }

    private fun importDialog() {
        val input = EditText(this).apply {
            hint = "Paste a VEYRA: recipe code"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setTextColor(C.TEXT)
        }
        val clip = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        val txt = clip?.getItemAt(0)?.text?.toString()
        val tag = listOf("VEYRA:", "SNAPLINE:").firstOrNull { txt?.contains(it) == true }
        if (txt != null && tag != null) input.setText(txt.substring(txt.indexOf(tag)).trim())
        AlertDialog.Builder(this)
            .setTitle("Import recipe")
            .setView(input)
            .setPositiveButton("Import") { _, _ ->
                val r = Recipe.fromCode(input.text.toString())
                if (r == null) Toast.makeText(this, "That code isn't a Veyra recipe", Toast.LENGTH_SHORT).show()
                else { store.upsert(r); render(); Toast.makeText(this, "Added ${r.name}", Toast.LENGTH_SHORT).show() }
            }
            .setNeutralButton("Scan QR from photo") { _, _ ->
                startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" }, 41)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != 41 || resultCode != RESULT_OK || uri == null) return
        Thread {
            val text = try {
                val b = contentResolver.openInputStream(uri)?.use {
                    android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 })
                }
                b?.let { Qr.decode(it) }
            } catch (e: Exception) { null }
            runOnUiThread {
                val r = text?.let { Recipe.fromCode(it) }
                if (r == null) Toast.makeText(this, "No Veyra recipe QR found in that picture", Toast.LENGTH_SHORT).show()
                else { store.upsert(r); render(); Toast.makeText(this, "Added ${r.name}", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }
}

// ───────────────────────── Recipe editor ─────────────────────────

class RecipeEditActivity : Activity() {
    private lateinit var store: RecipeStore
    private lateinit var r: Recipe
    private lateinit var preview: android.widget.ImageView
    private lateinit var sample: Bitmap
    private lateinit var body: LinearLayout
    private var baseRow: LinearLayout? = null
    private var toneRow: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = RecipeStore(this)
        val id = intent.getStringExtra("id")
        r = store.byId(id)?.copy() ?: Recipe(Recipe.newId(), "My recipe", base = 7)
        val shareBtn = pill("Share", false, mono = false) {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_TEXT, "Veyra recipe \"${r.name}\"\n${r.shareCode()}")
            }, "Share recipe"))
        }
        body = screen(if (id == null) "New recipe" else "Edit recipe", shareBtn)
        sample = makeSample()
        build()
    }

    private fun build() {
        val name = EditText(this).apply {
            setText(r.name); setTextColor(C.TEXT); textSize = 17f
            background = roundBg(C.CARD, dp(10).toFloat(), dp(1), C.LINE)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setSingleLine()
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) { r.name = s?.toString()?.ifBlank { "Recipe" } ?: "Recipe" }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        body.addView(name, lp(MATCH, WRAP))

        val pv = hbox()
        val before = android.widget.ImageView(this).apply { setImageBitmap(sample); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
        preview = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
        pv.addView(before, lp(0, dp(110), 1f))
        pv.addView(preview, lp(0, dp(110), 1f)); preview.margin(this, l = 4)
        body.addView(pv, lp(MATCH, WRAP)); pv.margin(this, t = 10)
        val cap = hbox()
        cap.addView(label("Before", 10f, C.DIM), lp(0, WRAP, 1f))
        cap.addView(label("After", 10f, C.AMBER), lp(0, WRAP, 1f))
        body.addView(cap, lp(MATCH, WRAP))

        body.addView(sectionTitle("Image control"))
        baseRow = vbox()
        body.addView(baseRow, lp(MATCH, WRAP))
        renderBases()

        body.addView(sectionTitle("Adjustments"))
        slider("Saturation", -4, 4, r.sat) { r.sat = it }
        slider("Hue", -4, 4, r.hue) { r.hue = it }
        slider("High / low key", -4, 4, r.key) { r.key = it }
        slider("Contrast", -4, 4, r.contrast) { r.contrast = it }
        slider("Highlight contrast", -4, 4, r.hiCon) { r.hiCon = it }
        slider("Shadow contrast", -4, 4, r.shCon) { r.shCon = it }
        slider("Shading", -4, 4, r.shading) { r.shading = it }
        slider("Grain", 0, 3, r.grain) { r.grain = it }

        body.addView(sectionTitle("Toning (black & white looks)"))
        toneRow = hbox()
        body.addView(toneRow, lp(MATCH, WRAP))
        renderTones()

        body.addView(sectionTitle("White balance shift"))
        slider("Amber ↔ Blue", -7, 7, r.wbA) { r.wbA = it }
        slider("Green ↔ Magenta", -7, 7, r.wbG) { r.wbG = it }

        body.addView(sectionTitle("Save"))
        val row1 = hbox()
        for (i in 1..3) {
            val p = pill("Save to U$i", store.slot(i) == r.id, mono = false) { save(i) }
            row1.addView(p, lp(0, WRAP, 1f)); p.margin(this, l = 3, r = 3)
        }
        body.addView(row1, lp(MATCH, WRAP))
        val saveBtn = label("Save recipe", 15f, C.BG, bold = true).apply {
            gravity = Gravity.CENTER
            background = roundBg(C.AMBER, dp(12).toFloat())
            setOnClickListener { save(0) }
        }
        body.addView(saveBtn, lp(MATCH, dp(48))); saveBtn.margin(this, t = 10)
        if (store.byId(r.id) != null) {
            val del = label("Delete recipe", 14f, C.RED).apply {
                gravity = Gravity.CENTER
                setOnClickListener {
                    AlertDialog.Builder(this@RecipeEditActivity).setTitle("Delete ${r.name}?")
                        .setPositiveButton("Delete") { _, _ -> store.delete(r.id); finish() }
                        .setNegativeButton("Cancel", null).show()
                }
            }
            body.addView(del, lp(MATCH, dp(48))); del.margin(this, t = 6)
        }
        updatePreview()
    }

    private fun renderBases() {
        val box = baseRow ?: return
        box.removeAllViews()
        for (chunk in BASES.indices.chunked(3)) {
            val line = hbox()
            for (i in chunk) {
                val p = pill(BASES[i], r.base == i, mono = false) { r.base = i; renderBases(); updatePreview() }
                p.textSize = 11f
                line.addView(p, lp(0, WRAP, 1f)); p.margin(this, l = 2, r = 2, b = 4)
            }
            box.addView(line, lp(MATCH, WRAP))
        }
    }

    private fun renderTones() {
        val box = toneRow ?: return
        box.removeAllViews()
        for (i in TONINGS.indices) {
            val p = pill(TONINGS[i], r.toning == i, mono = false) { r.toning = i; renderTones(); updatePreview() }
            p.textSize = 11f
            box.addView(p, lp(0, WRAP, 1f)); p.margin(this, l = 2, r = 2)
        }
    }

    private fun slider(name: String, min: Int, max: Int, value: Int, set: (Int) -> Unit) {
        val row = hbox().apply { minimumHeight = dp(40) }
        val title = label(name, 12f, 0xFFCFCFCF.toInt())
        val v = label("", 12f, C.TEXT, mono = true).apply { gravity = Gravity.END }
        fun show(x: Int) { v.text = if (x > 0) "+$x" else x.toString() }
        show(value)
        val sb = SeekBar(this).apply {
            this.max = max - min
            progress = value - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val x = p + min
                    set(x); show(x); updatePreview()
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        row.addView(title, lp(dp(126), WRAP))
        row.addView(sb, lp(0, WRAP, 1f))
        row.addView(v, lp(dp(32), WRAP))
        body.addView(row, lp(MATCH, WRAP))
    }

    private fun updatePreview() {
        val out = sample.copy(Bitmap.Config.ARGB_8888, true)
        Processor.apply(out, r, Lut.build(r, 17))
        preview.setImageBitmap(out)
    }

    private fun save(slot: Int) {
        store.upsert(r)
        if (slot > 0) store.setSlot(slot, r.id)
        store.currentId = r.id
        Toast.makeText(this, if (slot > 0) "Saved to U$slot" else "Saved", Toast.LENGTH_SHORT).show()
        finish()
    }

    /** A small test scene: sky, skin, foliage, neutrals and a grey ramp. */
    private fun makeSample(): Bitmap {
        val w = 320; val h = 200
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint()
        for (y in 0 until 90) {
            val t = y / 90f
            p.color = Color.rgb((110 + 80 * t).toInt(), (160 + 50 * t).toInt(), (220 - 10 * t).toInt())
            c.drawLine(0f, y.toFloat(), w.toFloat(), y.toFloat(), p)
        }
        val blocks = intArrayOf(0xFFD9A07A.toInt(), 0xFF4F7A3A.toInt(), 0xFFB83A2E.toInt(), 0xFFE6C44A.toInt(), 0xFF2E5C8A.toInt(), 0xFF8A8A8A.toInt())
        for (i in blocks.indices) { p.color = blocks[i]; c.drawRect(i * w / 6f, 90f, (i + 1) * w / 6f, 160f, p) }
        for (x in 0 until w) {
            val g = (x * 255 / (w - 1))
            p.color = Color.rgb(g, g, g)
            c.drawLine(x.toFloat(), 160f, x.toFloat(), h.toFloat(), p)
        }
        return b
    }
}

// ───────────────────────── Camera menu ─────────────────────────

class MenuActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        body = screen("Camera")
        render()
    }

    override fun onResume() { super.onResume(); render() }

    private fun cycle(key: String, def: Int, size: Int) { prefs.setI(key, (prefs.i(key, def) + 1) % size); render() }
    private fun flip(key: String, def: Boolean) { prefs.setB(key, !prefs.b(key, def)); render() }
    private fun onOff(v: Boolean) = if (v) "On" else "Off"

    private fun addRow(k: String, v: String, hi: Boolean = false, act: () -> Unit) {
        val r = row(k, v, hi, act)
        body.addView(r, lp(MATCH, WRAP))
        body.addView(View(this).apply { setBackgroundColor(0xFF1E1E1E.toInt()) }, lp(MATCH, 1))
    }

    private fun render() {
        body.removeAllViews()
        val lenses = LensScanner.scan(this)
        val rawOk = lenses.any { it.rawOk }

        body.addView(sectionTitle("Image"))
        addRow("Aspect ratio", Opt.RATIO_NAMES[prefs.i("ratio", 0)]) { cycle("ratio", 0, Opt.RATIOS.size) }
        addRow("File format", if (!rawOk) "JPG (no RAW on this phone)" else if (prefs.b("raw", true)) "DNG + JPG" else "JPG", prefs.b("raw", true) && rawOk) { if (rawOk) flip("raw", true) }
        val hiResLens = lenses.firstOrNull { it.hiResOk && it.name == "Main" }
        if (hiResLens != null) addRow("Full resolution (${hiResLens.maxMp}MP)", if (prefs.b("hiRes", true)) "On · main camera, no RAW" else "Off · ${hiResLens.mp}MP + RAW", prefs.b("hiRes", true)) { flip("hiRes", true) }
        else addRow("Full resolution", "Not offered by this phone") { }
        addRow("Date stamp", onOff(prefs.b("stamp", false)), prefs.b("stamp", false)) { flip("stamp", false) }
        val bOn = prefs.b("borderOn", false)
        addRow("Border", if (bOn) BorderCfg.STYLES[BorderCfg.from(prefs.s("borderCfg")).style] + " · on" else "Off · edit", bOn) {
            startActivity(Intent(this, BorderEditActivity::class.java))
        }
        val bf = prefs.f("bokehF", 0f)
        addRow("Aperture look (blur)", if (bf == 0f) "Off" else String.format(Locale.US, "F%.1f", bf), bf > 0f) {
            val i = Opt.BOKEH_F.indexOfFirst { Math.abs(it - bf) < 0.01f }
            prefs.setF("bokehF", Opt.BOKEH_F[(i + 1) % Opt.BOKEH_F.size]); render()
        }
        addRow("JPG quality", if (prefs.i("quality", 0) == 1) "100" else "95") { cycle("quality", 0, 2) }

        body.addView(sectionTitle("Exposure"))
        val nd = Opt.ND_STOPS[prefs.i("nd", 0)]
        addRow("ND filter (imitated)", if (nd == 0) "Off" else "ND$nd · ${1 shl nd} frames", nd > 0) { cycle("nd", 0, Opt.ND_STOPS.size) }
        addRow("Metering", Opt.METERS[prefs.i("meter", 0)], prefs.i("meter", 0) > 0) { cycle("meter", 0, Opt.METERS.size) }
        addRow("Snap focus distance", Opt.snapName(Opt.SNAP_M[prefs.i("snap", 2)]), true) { cycle("snap", 2, Opt.SNAP_M.size) }

        body.addView(sectionTitle("Drive"))
        addRow("Drive mode", Drive.NAMES[Drive.current(prefs)], Drive.current(prefs) != 0) {
            startActivity(Intent(this, DriveActivity::class.java))
        }
        addRow("Touch shutter", onOff(prefs.b("touchShoot", false)), prefs.b("touchShoot", false)) { flip("touchShoot", false) }

        body.addView(sectionTitle("Display & controls"))
        addRow("Electronic level", onOff(prefs.b("level", true)), prefs.b("level", true)) { flip("level", true) }
        addRow("Highlight warning (zebra)", onOff(prefs.b("zebra", false)), prefs.b("zebra", false)) { flip("zebra", false) }
        addRow("Grid", onOff(prefs.b("grid", true))) { flip("grid", true) }
        addRow("Live histogram", onOff(prefs.b("hist", true)), prefs.b("hist", true)) { flip("hist", true) }
        addRow("Suggest recipe from the light", onOff(prefs.b("suggest", true)), prefs.b("suggest", true)) { flip("suggest", true) }
        addRow("Save location (GPS)", onOff(prefs.b("gps", false)), prefs.b("gps", false)) {
            val on = !prefs.b("gps", false)
            prefs.setB("gps", on)
            if (on && !Geo.allowed(this)) requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 5)
            render()
        }
        addRow("Focus peaking colour", Opt.PEAK_COLORS[prefs.i("peakCol", 1)]) { cycle("peakCol", 1, Opt.PEAK_COLORS.size) }
        val vr = prefs.i("vfRot", 0)
        addRow("Viewfinder rotation fix", if (vr == 0) "Off" else "${vr * 90}°", vr != 0) { cycle("vfRot", 0, 4) }
        val perLens = getSharedPreferences("snapline", MODE_PRIVATE).all.keys.count { it.startsWith("vfRot_") }
        addRow("Reset viewfinder rotation", if (vr != 0 || perLens > 0) "Reset all lenses" else "Normal", vr != 0 || perLens > 0) {
            val sp = getSharedPreferences("snapline", MODE_PRIVATE)
            val ed = sp.edit()
            sp.all.keys.filter { it.startsWith("vfRot_") }.forEach { ed.remove(it) }
            ed.putInt("vfRot", 0).apply()
            Toast.makeText(this, "Viewfinder rotation back to normal", Toast.LENGTH_SHORT).show()
            render()
        }
        addRow("Volume keys", if (prefs.b("volShutter", true)) "Shutter" else "Volume", prefs.b("volShutter", true)) { flip("volShutter", true) }

        body.addView(label("Only use the rotation fix if the viewfinder looks sideways on your phone. If just one lens is sideways, long-press the focal-length label on the viewfinder (e.g. \"28mm · Main\") to turn that lens only.", 11f, C.DIM2).apply { setPadding(0, dp(6), 0, 0) })

        body.addView(sectionTitle("Quick launch"))
        addRow("Open Veyra fast", "How to") {
            AlertDialog.Builder(this).setTitle("Open Veyra fast")
                .setMessage("Every phone is a little different — use whichever your phone has:\n\n" +
                    "• Quick Settings tile (all phones, Android 7+): pull down the notification shade, tap the pencil / edit button, drag the Veyra tile in.\n\n" +
                    "• App shortcuts: long-press the Veyra icon for Recipes and Gallery.\n\n" +
                    "• Samsung: Settings → Advanced features → Side button → Double press → Open app → Veyra.\n\n" +
                    "• Xiaomi / Redmi / POCO: Settings → Additional settings → Gesture shortcuts → Launch camera (where the phone allows another app).\n\n" +
                    "• Pixel, Motorola, OnePlus and others: the double-press power gesture opens the default camera — Veyra works there when the phone lets you choose it as the camera app.\n\n" +
                    "• Lock screen: Veyra opens over the lock screen when a lock-screen camera shortcut launches it.")
                .setPositiveButton("OK", null).show()
        }

        body.addView(sectionTitle("Storage"))
        addRow("Keep originals for re-apply", onOff(prefs.b("keepOrig", true)) + " · ${Originals.count(this)} (${Originals.sizeMb(this)} MB)", prefs.b("keepOrig", true)) { flip("keepOrig", true) }
        addRow("Clear kept originals", "Free space") {
            AlertDialog.Builder(this).setTitle("Clear kept originals?")
                .setMessage("Your photos stay. Older photos just can't be re-rendered with another recipe unless they have RAW.")
                .setPositiveButton("Clear") { _, _ -> Originals.clear(this); render() }
                .setNegativeButton("Cancel", null).show()
        }
        val locked = (prefs.s("blocked") ?: "").split(",").count { it.isNotBlank() }
        if (locked > 0) addRow("Locked lenses", "$locked hidden · tap to re-check") {
            prefs.setS("blocked", null); prefs.setB("lensesChanged", true); render()
        }

        body.addView(sectionTitle("Help"))
        addRow("Send problem report", "Share") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Veyra problem report")
                putExtra(Intent.EXTRA_TEXT, AppLog.report(this@MenuActivity))
            }, "Send problem report"))
        }

        body.addView(sectionTitle("About"))
        addRow("Cameras on this phone", "${lenses.size} · " + lenses.joinToString(" · ") { "${it.eq}mm" }) {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        addRow("Recipes", "Open library") { startActivity(Intent(this, RecipesActivity::class.java)) }
        addRow("Gallery", "Open") { startActivity(Intent(this, GalleryActivity::class.java)) }
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }
        addRow("Version", ver ?: "") { }
    }
}

fun Context.toastMsg(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
