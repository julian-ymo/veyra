package com.julianymo.snapline

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.DngCreator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.Size
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class MainActivity : Activity(), CameraController.Listener, SensorEventListener {

    private lateinit var prefs: Prefs
    private lateinit var store: RecipeStore
    private lateinit var log: ShotLog
    private lateinit var cam: CameraController
    private val ui = Handler(Looper.getMainLooper())
    private val saver = Executors.newSingleThreadExecutor()

    private var lenses: List<Lens> = emptyList()
    private var focal = 28
    private var st: SurfaceTexture? = null
    private var deviceDeg = 0
    private var roll = 0f
    private var busy = false
    private var meterExp = 8_000_000L
    private var meterIso = 100
    private var dialKey = -1

    private lateinit var gl: GlPreview
    private lateinit var overlay: OverlayView
    private lateinit var vf: AspectFrame
    private lateinit var modeBtn: TextView
    private lateinit var fileTv: TextView
    private lateinit var ratioBtn: TextView
    private lateinit var ndBtn: TextView
    private lateinit var recipeChip: TextView
    private lateinit var focalTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var focusBox: TextView
    private lateinit var mfWrap: LinearLayout
    private lateinit var mfBar: SeekBar
    private lateinit var mfLabel: TextView
    private lateinit var stripScroll: HorizontalScrollView
    private lateinit var strip: LinearLayout
    private lateinit var multiImg: ImageView
    private val reads = arrayOfNulls<TextView>(4)
    private lateinit var ruler: RulerView
    private lateinit var dialScroll: HorizontalScrollView
    private lateinit var dialRow: LinearLayout
    private lateinit var lensRow: LinearLayout
    private lateinit var amRow: LinearLayout
    private lateinit var rootL: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var topSpacer: View
    private lateinit var menuBtn: TextView
    private lateinit var holderV: FrameLayout
    private lateinit var rrRow: LinearLayout
    private lateinit var dialHolderV: FrameLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var bSp1: View
    private lateinit var bSp2: View
    private var isHoriz = false
    private lateinit var drivePanel: LinearLayout
    private val auto get() = prefs.b("auto", true)
    private var lastVals = arrayOf("", "", "", "")
    private lateinit var thumb: ImageView
    private lateinit var shutter: ShutterButton
    private lateinit var recipeBtn: TextView
    private val rotatables = mutableListOf<View>()

    private var orientListener: OrientationEventListener? = null
    private var sensorMgr: SensorManager? = null

    // drive modes
    private var intervalOn = false
    @Volatile private var intervalStack: Stacker? = null
    private var intervalShots = 0
    private var intervalFails = 0
    private var intervalMeta: ShotMeta? = null
    private var intervalName = ""
    private var multi: Stacker? = null
    private var multiMeta: ShotMeta? = null
    private var multiName = ""

    private val hideStatus = Runnable { statusTv.visibility = View.GONE }
    private lateinit var histView: HistView
    private lateinit var suggestChip: TextView
    private lateinit var controls: LinearLayout
    private var countdown = 0
    private val tick = Runnable { tickTimer() }
    private var lastSuggest = 0L
    private var suggested: Recipe? = null

    companion object {
        val SHUTTERS = longArrayOf(
            250_000L, 500_000L, 1_000_000L, 2_000_000L, 4_000_000L, 8_000_000L, 16_666_667L, 33_333_333L,
            66_666_667L, 125_000_000L, 250_000_000L, 500_000_000L, 1_000_000_000L, 2_000_000_000L,
            4_000_000_000L, 8_000_000_000L, 15_000_000_000L, 30_000_000_000L
        )
        val ISOS = intArrayOf(0, 50, 100, 200, 400, 800, 1600, 3200, 6400, 12800)
        val MODES = arrayOf("P", "Av", "Tv", "TAv", "M")

        fun shutterName(ns: Long): String =
            if (ns >= 1_000_000_000L) {
                val s = ns / 1e9
                if (s >= 10) "${s.roundToInt()}s" else String.format(Locale.US, "%.1fs", s).replace(".0s", "s")
            } else "1/" + (1e9 / ns).roundToLong()
    }

    // ───────────────────────── lifecycle ─────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        AppLog.init(this)
        Fonts.init(this)
        prefs = Prefs(this)
        store = RecipeStore(this)
        log = ShotLog(this)
        cam = CameraController(this, this)
        lenses = usableLenses()
        val stops = LensScanner.stops(lenses)
        // Always open on 1× — the main camera at its own focal length.
        focal = lenses.firstOrNull { it.name == "Main" }?.eq ?: stops.firstOrNull()?.first ?: 28
        loadSettings()
        buildUi()
        if (!prefs.b("setupDone", false)) startActivity(Intent(this, SetupActivity::class.java))
        askPermissions()
        if (intent?.action == MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE) {
            if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
            else window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        handleOpen(intent)
        AppLog.crash(this)?.let {
            android.app.AlertDialog.Builder(this)
                .setTitle("Veyra closed unexpectedly last time")
                .setMessage("Send a problem report so it can be fixed? It includes your phone model, camera list and the error — no photos.")
                .setPositiveButton("Send report") { _, _ -> shareReport(); AppLog.clearCrash(this) }
                .setNegativeButton("Not now") { _, _ -> AppLog.clearCrash(this) }
                .show()
        }
        orientListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o == OrientationEventListener.ORIENTATION_UNKNOWN) return
                // Only switch when the phone is clearly turned (within 30° of the new side), so
                // tilting it back or holding it nearly flat doesn't flip the screen.
                val d = ((o + 45) / 90 * 90) % 360
                if (d == deviceDeg) return
                val off = Math.abs(((o - d + 540) % 360) - 180)
                if (off > 30) return
                if (!uprightEnough) return
                deviceDeg = d; onDeviceRotated()
            }
        }
        sensorMgr = getSystemService(SENSOR_SERVICE) as SensorManager
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpen(intent)
    }

    /** App-icon shortcuts open straight into a screen. */
    private fun shareReport() {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Veyra problem report")
            putExtra(Intent.EXTRA_TEXT, AppLog.report(this@MainActivity))
        }, "Send problem report"))
    }

    /** Rotation fix for one lens (long-press the focal label), else the global one from the menu. */
    private fun rotFor(l: Lens?): Int {
        if (l == null) return prefs.i("vfRot", 0).coerceIn(0, 3)
        val own = prefs.i("vfRot_" + l.key, -1)
        return if (own in 0..3) own else prefs.i("vfRot", 0).coerceIn(0, 3)
    }

    private var lastPreview: Size? = null

    private fun fitViewfinder() {
        val lens = cam.lens ?: return
        val p = lastPreview ?: return
        // The camera picture is drawn for the phone held upright; when the screen turns, turn it back.
        gl.rotFix = (rotFor(lens) + (4 - displayIdx()) % 4) % 4
        val sideways = (lens.sensorOrientation % 180 != 0) != (gl.rotFix % 2 == 1)
        vf.aspect = if (sideways) p.height.toFloat() / p.width else p.width.toFloat() / p.height
    }

    private fun handleOpen(i: Intent?) {
        when (i?.getStringExtra("open")) {
            "recipes" -> startActivity(Intent(this, RecipesActivity::class.java))
            "gallery" -> startActivity(Intent(this, GalleryActivity::class.java))
        }
        i?.removeExtra("open")
    }

    override fun onResume() {
        super.onResume()
        store.load()
        loadSettings()
        applyDisplayPrefs()
        applyRecipe(store.current(), false)
        refreshAll()
        if (drivePanel.visibility == View.VISIBLE) buildDrivePanel()
        gl.onResume()
        orientListener?.enable()
        sensorMgr?.let { sm ->
            sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        }
        loadLastThumb()
        if (prefs.b("gps", false)) Geo.start(this)
    }

    override fun onPause() {
        super.onPause()
        if (intervalOn) stopInterval()
        cam.close()
        gl.onPause()
        orientListener?.disable()
        sensorMgr?.unregisterListener(this)
        Geo.stop()
        if (countdown > 0) { countdown = 0; ui.removeCallbacks(tick) }
    }

    override fun onDestroy() {
        super.onDestroy()
        cam.release()
        saver.shutdown()
    }

    private fun blocked(): Set<String> = (prefs.s("blocked") ?: "").split(",").filter { it.isNotBlank() }.toSet()

    private fun usableLenses(): List<Lens> {
        val all = LensScanner.scan(this)
        val ok = all.filter { it.key !in blocked() }
        return if (ok.isEmpty()) all else ok
    }

    private fun hasCam() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions() {
        val need = mutableListOf<String>()
        if (!hasCam()) need.add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= 28 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasCam()) openCamera() else status("Camera permission is needed", 4000)
    }

    private fun openCamera() {
        if (!hasCam()) return
        val s = st ?: return
        val l = LensScanner.lensFor(lenses, focal)
        if (l == null) { status("No usable camera found", 4000); return }
        cam.open(l, s, prefs.b("raw", true), wantHiRes())
    }

    /** 50MP only for Single and Self-timer; interval, multi-exposure and brackets shoot 12MP (speed + memory). */
    private fun wantHiRes(): Boolean = prefs.b("hiRes", true) && Drive.current(prefs) in setOf(0, 5)

    private fun loadSettings() {
        val s = cam.s
        s.mode = prefs.i("mode", 1)
        s.shutterNs = SHUTTERS[prefs.i("shIdx", 4).coerceIn(0, SHUTTERS.size - 1)]
        s.iso = prefs.i("iso", 0)
        s.ev = prefs.f("ev", 0f)
        s.focusMode = prefs.i("fm", 0)
        s.snapM = Opt.SNAP_M[prefs.i("snap", 2).coerceIn(0, Opt.SNAP_M.size - 1)]
        s.mfDiopter = prefs.f("mf", 0f)
        s.aperture = prefs.f("ap", 0f)
        s.meter = prefs.i("meter", 0)
        if (auto) {
            // Auto: the camera decides everything; aperture stays at the lens's own default.
            s.mode = 0; s.focusMode = 1; s.iso = 0; s.aperture = 0f
        }
    }

    private fun saveSettings() {
        val s = cam.s
        if (auto) { prefs.setF("ev", s.ev); return }
        prefs.setI("mode", s.mode)
        prefs.setI("shIdx", SHUTTERS.indexOfFirst { it == s.shutterNs }.coerceAtLeast(0))
        prefs.setI("iso", s.iso)
        prefs.setF("ev", s.ev)
        prefs.setI("fm", s.focusMode)
        prefs.setF("mf", s.mfDiopter)
        prefs.setF("ap", s.aperture)
    }

    // ───────────────────────── UI ─────────────────────────

    private fun smallBtn(text: String, onClick: () -> Unit): TextView = label(text, 12f, C.TEXT, mono = true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(36); minWidth = dp(40)
        setPadding(dp(8), 0, dp(8), 0)
        background = roundBg(0, dp(8).toFloat(), dp(1), C.LINE)
        setOnClickListener { onClick() }
    }

    private fun buildUi() {
        val root = vbox().apply { setBackgroundColor(Color.BLACK) }
        rootL = root

        // top bar
        val top = hbox().apply { setPadding(dp(10), dp(8), dp(8), dp(6)) }
        topBar = top
        modeBtn = smallBtn("Av") { cycleMode() }.apply {
            background = roundBg(C.TEXT, dp(6).toFloat()); setTextColor(C.BG)
        }
        fileTv = label("JPG", 11f, C.DIM, mono = true).apply { setPadding(dp(8), 0, dp(4), 0) }
        ratioBtn = smallBtn("3:2") { cycleRatio() }
        ndBtn = smallBtn("ND") { cycleNd() }
        menuBtn = smallBtn("☰") { startActivity(Intent(this, MenuActivity::class.java)) }.apply { contentDescription = "Camera menu" }
        top.addView(modeBtn)
        top.addView(fileTv)
        top.addView(ratioBtn)
        topSpacer = spacer()
        top.addView(topSpacer)
        for (v in listOf(ndBtn, menuBtn)) { top.addView(v); v.margin(this, l = 6) }
        root.addView(top, lp(MATCH, WRAP))

        // viewfinder
        val holder = FrameLayout(this)
        holderV = holder
        vf = AspectFrame(this, 3f / 4f)
        gl = GlPreview(this)
        gl.onTexture = { tex -> st = tex; openCamera() }
        gl.onLuma = { mean -> cam.feedLuma(mean) }
        gl.onStats = { clip, hist ->
            cam.feedClip(clip)
            if (histView.visibility == View.VISIBLE) { histView.clip = clip; histView.bins = hist }
        }
        vf.addView(gl, FrameLayout.LayoutParams(MATCH, MATCH))
        multiImg = ImageView(this).apply { alpha = 0.45f; scaleType = ImageView.ScaleType.FIT_XY; visibility = View.GONE }
        vf.addView(multiImg, FrameLayout.LayoutParams(MATCH, MATCH))
        overlay = OverlayView(this)
        vf.addView(overlay, FrameLayout.LayoutParams(MATCH, MATCH))
        overlay.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateFrame() }

        recipeChip = label("", 12f, C.TEXT, bold = true).apply {
            background = roundBg(0xA6000000.toInt(), dp(16).toFloat(), dp(1), C.AMBER)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            setOnClickListener { toggleStrip() }
        }
        vf.addView(recipeChip, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START).apply { setMargins(dp(10), dp(10), 0, 0) })
        focalTv = label("", 12f, C.AMBER, mono = true).apply {
            background = roundBg(0x99000000.toInt(), dp(14).toFloat())
            setPadding(dp(9), dp(5), dp(9), dp(5))
            setOnLongClickListener {
                val l = cam.lens
                if (l != null) {
                    val n = (rotFor(l) + 1) % 4
                    prefs.setI("vfRot_" + l.key, n)
                    fitViewfinder()
                    status("Viewfinder turned ${n * 90}° for ${l.name}", 1800)
                }
                true
            }
        }
        vf.addView(focalTv, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(10), dp(10), 0) })
        suggestChip = label("", 11f, C.TEXT).apply {
            background = roundBg(0xA6000000.toInt(), dp(14).toFloat(), dp(1), C.GREEN)
            setPadding(dp(10), dp(5), dp(10), dp(5)); visibility = View.GONE
            setOnClickListener { suggested?.let { applyRecipe(it, true) }; visibility = View.GONE }
        }
        vf.addView(suggestChip, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START).apply { setMargins(dp(10), dp(48), 0, 0) })
        histView = HistView(this)
        vf.addView(histView, FrameLayout.LayoutParams(dp(104), dp(44), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(10), dp(10)) })
        statusTv = label("", 13f, C.TEXT, mono = true).apply {
            background = roundBg(0xB3000000.toInt(), dp(8).toFloat())
            setPadding(dp(12), dp(7), dp(12), dp(7)); visibility = View.GONE
        }
        vf.addView(statusTv, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, dp(56), 0, 0) })
        focusBox = label("", 12f, C.TEXT, mono = true).apply {
            background = roundBg(0x99000000.toInt(), dp(6).toFloat())
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { cycleSnap() }
        }
        vf.addView(focusBox, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(10), 0, 0, dp(10)) })

        mfWrap = vbox().apply {
            background = roundBg(0xB3000000.toInt(), dp(8).toFloat())
            setPadding(dp(10), dp(6), dp(10), dp(4)); visibility = View.GONE
        }
        mfLabel = label("MF", 11f, C.GREEN, mono = true)
        mfBar = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) setMf(p) }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) { saveSettings() }
            })
        }
        mfWrap.addView(mfLabel)
        mfWrap.addView(mfBar, lp(MATCH, dp(32)))
        vf.addView(mfWrap, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { setMargins(dp(10), 0, dp(10), dp(10)) })

        strip = hbox().apply { setPadding(dp(10), dp(10), dp(10), dp(10)) }
        stripScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xEE121212.toInt())
            addView(strip)
            visibility = View.GONE
        }
        vf.addView(stripScroll, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        drivePanel = vbox().apply {
            background = roundBg(0xF2121212.toInt(), dp(18).toFloat())
            setPadding(dp(14), dp(12), dp(14), dp(14))
            visibility = View.GONE
            isClickable = true
        }
        vf.addView(drivePanel, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))

        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (abs(velocityX) > abs(velocityY) && abs(velocityX) > 500) {
                    stepRecipe(if (velocityX < 0) 1 else -1); return true
                }
                return false
            }
            override fun onSingleTapUp(e: MotionEvent): Boolean { onViewfinderTap(e.x, e.y); return true }
            // Long-press: drop the tap-focus lock and go back to continuous AF.
            override fun onLongPress(e: MotionEvent) {
                if (cam.s.focusMode != 1 || overlay.afPoint == null) return
                cam.clearTapFocus(); overlay.afPoint = null; overlay.invalidate()
                status("Continuous AF", 900)
            }
        })
        overlay.setOnTouchListener { _, e -> gd.onTouchEvent(e) }
        holder.addView(vf, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        controls = vbox().apply { gravity = Gravity.CENTER_VERTICAL }

        // exposure readouts
        val rr = hbox().apply { gravity = Gravity.CENTER; setPadding(dp(6), dp(4), dp(6), 0) }
        rrRow = rr
        for (i in 0..3) {
            val t = label("", 16f, C.TEXT, mono = true).apply {
                gravity = Gravity.CENTER; minHeight = dp(46)
                setOnClickListener { toggleDial(i) }
            }
            reads[i] = t
            rotatables.add(t)
            rr.addView(t, lp(0, WRAP, 1f))
        }

        // ruler / dial
        val dialHolder = FrameLayout(this)
        dialHolderV = dialHolder
        ruler = RulerView(this).apply {
            stops = LensScanner.stops(lenses); current = focal
            onPick = { setFocal(it) }
        }
        dialHolder.addView(ruler, FrameLayout.LayoutParams(MATCH, MATCH))
        dialRow = hbox().apply { setPadding(dp(10), 0, dp(10), 0) }
        dialScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(Color.BLACK)
            addView(dialRow)
            visibility = View.GONE
        }
        dialHolder.addView(dialScroll, FrameLayout.LayoutParams(MATCH, MATCH))

        lensRow = hbox().apply { gravity = Gravity.CENTER; setPadding(0, dp(2), 0, dp(2)) }
        amRow = hbox().apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(6), dp(16), dp(2)) }

        // shutter row
        val bottom = hbox().apply { setPadding(dp(30), dp(6), dp(30), dp(14)) }
        bottomBar = bottom
        thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = roundBg(0xFF3A3F44.toInt(), dp(8).toFloat(), dp(1), 0xFF555555.toInt())
            clipToOutline = true
            contentDescription = "Gallery"
            setOnClickListener { startActivity(Intent(this@MainActivity, GalleryActivity::class.java)) }
        }
        shutter = ShutterButton(this).apply {
            isClickable = true
            contentDescription = "Take photo"
            setOnClickListener { shoot() }
            setOnLongClickListener { cancelMulti(); true }
        }
        recipeBtn = label("▤", 22f, C.AMBER).apply {
            gravity = Gravity.CENTER
            background = roundBg(C.CARD2, dp(26).toFloat())
            contentDescription = "Recipes"
            setOnClickListener { toggleStrip() }
            setOnLongClickListener { startActivity(Intent(this@MainActivity, RecipesActivity::class.java)); true }
        }
        rotatables.addAll(listOf(thumb, recipeBtn, statusTv))
        bSp1 = spacer(); bSp2 = spacer()
        bottom.addView(thumb, lp(dp(52), dp(52)))
        bottom.addView(bSp1)
        bottom.addView(shutter, lp(dp(78), dp(78)))
        bottom.addView(bSp2)
        bottom.addView(recipeBtn, lp(dp(52), dp(52)))

        // Same order in both layouts (top bar, viewfinder, controls, shutter); only the direction changes,
        // so the live viewfinder is never detached when the phone turns.
        if (isTablet()) {
            buildTablet(root, holder, bottom)
            setContentView(root)
            return
        }
        root.addView(holder, lp(MATCH, 0, 1f))
        root.addView(controls, lp(MATCH, WRAP))
        root.addView(bottom, lp(MATCH, WRAP))
        setContentView(root)
        applyLayout()
    }

    /** Unfolded foldables and tablets: icon column | viewfinder + readouts + ruler + lenses | panel with
     *  AUTO/MANUAL, Drive, an always-visible recipe list and the shutter. */
    private fun isTablet() = resources.configuration.smallestScreenWidthDp >= 600

    private lateinit var sideRecipes: LinearLayout
    private var sidePanel: LinearLayout? = null

    /** Right panel ≈ a third of the screen (240–320dp) so the viewfinder keeps most of the width. */
    private fun panelW(): Int = dp((resources.configuration.screenWidthDp * 0.34f).toInt().coerceIn(240, 320))

    private fun buildTablet(root: LinearLayout, holder: FrameLayout, bottom: LinearLayout) {
        isHoriz = true
        root.orientation = LinearLayout.HORIZONTAL
        // left icon column
        topBar.orientation = LinearLayout.VERTICAL
        topBar.gravity = Gravity.CENTER_HORIZONTAL
        topBar.layoutParams = lp(dp(64), MATCH)
        topBar.setPadding(dp(6), dp(16), dp(6), dp(16))
        topSpacer.layoutParams = lp(1, 0, 1f)
        fileTv.gravity = Gravity.CENTER
        for (v in listOf(fileTv, ratioBtn, ndBtn, menuBtn)) v.margin(this, t = 10)

        // centre column
        val centre = vbox()
        centre.addView(holder, lp(MATCH, 0, 1f))
        centre.addView(rrRow, lp(MATCH, WRAP))
        centre.addView(dialHolderV, lp(MATCH, dp(50)))
        centre.addView(lensRow, lp(MATCH, WRAP))
        centre.setPadding(0, dp(8), 0, dp(6))
        root.addView(centre, lp(0, MATCH, 1f))

        // right panel
        val panel = vbox().apply {
            setBackgroundColor(0xFF0A0A0A.toInt())
            setPadding(dp(12), dp(14), dp(12), dp(10))
        }
        panel.addView(amRow, lp(MATCH, WRAP))
        panel.addView(label("RECIPES", 11f, C.DIM2, bold = true).apply { letterSpacing = 0.1f; setPadding(dp(4), dp(14), 0, dp(6)) })
        sideRecipes = vbox()
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(sideRecipes) }
        panel.addView(sc, lp(MATCH, 0, 1f))
        val links = hbox().apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(4)) }
        val all = pill("All recipes", false, mono = false) { startActivity(Intent(this, RecipesActivity::class.java)) }
        val edit = pill("Edit", false, mono = false) {
            startActivity(Intent(this, RecipeEditActivity::class.java).putExtra("id", store.currentId))
        }
        links.addView(all, lp(0, WRAP, 1f)); links.addView(edit, lp(0, WRAP, 1f)); edit.margin(this, l = 8)
        panel.addView(links, lp(MATCH, WRAP))
        recipeBtn.visibility = View.INVISIBLE   // keeps its space so the shutter stays centred
        recipeBtn.isClickable = false
        bottom.orientation = LinearLayout.HORIZONTAL
        bottom.gravity = Gravity.CENTER
        bottom.setPadding(dp(16), dp(8), dp(16), dp(6))
        bSp1.layoutParams = lp(0, 1, 1f); bSp2.layoutParams = lp(0, 1, 1f)
        panel.addView(bottom, lp(MATCH, WRAP))
        sidePanel = panel
        root.addView(panel, lp(panelW(), MATCH))
        for (t in reads) t?.textSize = 16f
        refreshAmRow()
    }

    private fun buildSideRecipes() {
        if (!::sideRecipes.isInitialized) return
        sideRecipes.removeAllViews()
        for (r in store.list) {
            val on = r.id == store.currentId
            val row = hbox().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(7), dp(8), dp(7))
                background = roundBg(if (on) C.CARD2 else 0, dp(10).toFloat(), dp(1), if (on) C.AMBER else 0)
                setOnClickListener { applyRecipe(r, true) }
            }
            row.addView(SwatchView(this, Look.swatches(r)), lp(dp(44), dp(30)))
            val txt = vbox().apply { setPadding(dp(10), 0, 0, 0) }
            txt.addView(label(r.name, 13f, C.TEXT, bold = on).apply { maxLines = 1 })
            txt.addView(label(BASES[r.base], 10f, C.DIM2, mono = true).apply { maxLines = 1 })
            row.addView(txt, lp(0, WRAP, 1f))
            val slot = store.slotOf(r.id)
            if (slot > 0) row.addView(label("U$slot", 11f, C.AMBER, mono = true, bold = true))
            sideRecipes.addView(row, lp(MATCH, WRAP)); row.margin(this, b = 4)
        }
    }

    private fun refreshAll() {
        refreshTop(); refreshReads(); refreshLensRow(); refreshAmRow(); refreshFocus(); updateFrame()
        ruler.current = focal
        if (dialKey >= 0) buildDial(dialKey)
    }

    private fun refreshTop() {
        val l = cam.lens ?: LensScanner.lensFor(lenses, focal)
        if (l != null && !l.manualOk && cam.s.mode >= 2) cam.s.mode = 1
        modeBtn.text = MODES[cam.s.mode.coerceIn(0, 4)]
        modeBtn.visibility = if (auto) View.GONE else View.VISIBLE
        ratioBtn.text = Opt.RATIO_NAMES[prefs.i("ratio", 0).coerceIn(0, 3)]
        val nd = Opt.ND_STOPS[prefs.i("nd", 0).coerceIn(0, Opt.ND_STOPS.size - 1)]
        ndBtn.text = if (nd > 0) "ND$nd" else "ND"
        ndBtn.setTextColor(if (nd > 0) C.AMBER else C.DIM)
        val drive = prefs.i("drive", 0)
        fileTv.text = (if (cam.hiResActive) "${cam.lens?.maxMp ?: ""}MP " else "") +
            (if (cam.rawActive) "RAW+JPG" else "JPG") +
            Opt.METER_TAGS[cam.s.meter.coerceIn(0, 3)]
        val lens = LensScanner.lensFor(lenses, focal)
        if (lens != null) {
            val crop = focal > lens.eq + 1
            // Show what this shot will really be: full sensor when hi-res is running on this lens.
            val mp = if (cam.hiResActive && cam.lens?.key == lens.key) lens.maxMp else lens.mp
            focalTv.text = "${focal}mm · ${lens.name}${if (crop) " crop" else ""} · ${mp}MP"
        }
    }

    private fun readText(head: String, value: String, color: Int): CharSequence {
        val sb = SpannableStringBuilder("$head\n$value")
        sb.setSpan(RelativeSizeSpan(0.62f), 0, head.length, 0)
        sb.setSpan(ForegroundColorSpan(C.DIM2), 0, head.length, 0)
        sb.setSpan(ForegroundColorSpan(color), head.length + 1, sb.length, 0)
        return sb
    }

    private fun refreshReads() {
        val s = cam.s
        val l = cam.lens ?: LensScanner.lensFor(lenses, focal)
        val manual = l?.manualOk == true && s.mode >= 2
        val shutterTxt = if (manual) shutterName(s.shutterNs) else shutterName(meterExp)
        val ap = l?.apertures ?: FloatArray(0)
        val apTxt = when {
            ap.size > 1 -> String.format(Locale.US, "F%.1f", if (s.aperture > 0f) s.aperture else ap[0])
            !auto && prefs.f("bokehF", 0f) > 0f -> String.format(Locale.US, "F%.1f·look", prefs.f("bokehF", 0f))
            ap.size == 1 -> String.format(Locale.US, "F%.1f", ap[0])
            else -> "—"
        }
        val isoTxt = if (s.mode == 4 && s.iso > 0) s.iso.toString()
            else if (manual) "A" + cam.manualIso(s.shutterNs).coerceAtLeast(0)
            else "A$meterIso"
        val evTxt = String.format(Locale.US, "%+.1f", s.ev)
        val heads = arrayOf("SHUTTER", "APERTURE", "ISO", "EV")
        val vals = arrayOf(shutterTxt, apTxt, isoTxt, evTxt)
        lastVals = vals
        for (i in 0..3) {
            val locked = auto && i != 3
            val col = if (locked) C.DIM2 else if (dialKey == i || i == 1) C.AMBER else C.TEXT
            reads[i]?.text = readText(heads[i], vals[i], col)
            reads[i]?.background = when {
                dialKey == i -> roundBg(C.CARD2, dp(10).toFloat(), dp(1), C.AMBER)
                i == 1 && !locked -> roundBg(0, dp(10).toFloat(), dp(1), 0xFF5A5A5A.toInt())
                else -> null
            }
        }
    }

    /** 1× chip with a built-in 12MP | 50MP switch (normal binned mode + RAW, or the full sensor). */
    private fun mainChip(l: Lens, on: Boolean): View {
        val hi = prefs.b("hiRes", true)
        val wrap = hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = roundBg(0, dp(19).toFloat(), dp(1), if (on) C.AMBER else C.LINE)
        }
        val x = label(l.zoom, 12f, if (on) C.AMBER else C.TEXT, mono = true, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(6), 0); minHeight = dp(30)
            contentDescription = "Main camera, ${l.eq}mm"
            setOnClickListener { setFocal(l.eq) }
        }
        wrap.addView(x)
        fun seg(text: String, sel: Boolean, desc: String, act: () -> Unit) = label(text, 11f, if (sel) C.BG else C.DIM, mono = true, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(dp(9), 0, dp(9), 0); minHeight = dp(30)
            background = if (sel) roundBg(C.AMBER, dp(15).toFloat()) else null
            contentDescription = desc
            setOnClickListener { act() }
        }
        wrap.addView(seg("${l.mp}MP", !hi, "Main camera ${l.mp} megapixels, RAW plus JPG") { setMainRes(l, false) })
        wrap.addView(seg("${l.maxMp}MP", hi, "Main camera full sensor ${l.maxMp} megapixels, JPG only") { setMainRes(l, true) })
        wrap.setOnLongClickListener {
            status("${l.mp}MP: RAW + JPG, faster, better in low light  ·  ${l.maxMp}MP: JPG only, most detail", 3500); true
        }
        wrap.rotation = if (abs(rotTarget()) == 90f) 0f else rotTarget()   // a wide chip turned sideways would overlap its neighbours
        wrap.margin(this, l = 3, r = 3)
        return wrap
    }

    private fun setMainRes(l: Lens, hi: Boolean) {
        val before = wantHiRes()
        prefs.setB("hiRes", hi)
        val changed = before != wantHiRes()
        val wasOn = cam.lens?.key == l.key
        setFocal(l.eq)
        if (changed && wasOn) openCamera()
        status(if (hi && !wantHiRes()) "${l.maxMp}MP is used for Single shots; ${Drive.NAMES[Drive.current(prefs)]} shoots at ${l.mp}MP"
            else if (hi) "${l.maxMp}MP full sensor · JPG" else "${l.mp}MP · RAW + JPG", 2000)
    }

    private fun refreshLensRow() {
        lensRow.removeAllViews()
        val cur = LensScanner.lensFor(lenses, focal)
        for (l in lenses) {
            if (l.name == "Main" && l.hiResOk && l.maxMp > l.mp) {
                lensRow.addView(mainChip(l, l.key == cur?.key)); continue
            }
            val p = pill(l.zoom, l.key == cur?.key) { setFocal(l.eq) }
            p.contentDescription = "${l.name} camera, ${l.eq}mm"
            p.rotation = rotTarget()
            lensRow.addView(p); p.margin(this, l = 3, r = 3)
        }
        val fmNames = arrayOf("Snap", "AF", "MF")
        val fm = label(fmNames[cam.s.focusMode.coerceIn(0, 2)], 12f, C.GREEN, mono = true).apply {
            gravity = Gravity.CENTER; minWidth = dp(56); minHeight = dp(36)
            setPadding(dp(12), 0, dp(12), 0)
            background = roundBg(0, dp(18).toFloat(), dp(1), C.GREEN)
            contentDescription = "Focus mode"
            setOnClickListener { cycleFocusMode() }
        }
        fm.rotation = rotTarget()
        if (!auto) { lensRow.addView(fm); fm.margin(this, l = 6) }
    }

    /** Portrait: top bar, viewfinder, controls, shutter row (top to bottom).
     *  Landscape (or tablets / unfolded foldables): the same pieces left to right, like the phone's own camera. */
    private fun applyLayout() {
        val cfg = resources.configuration
        if (isTablet()) { sidePanel?.layoutParams = lp(panelW(), MATCH); refreshAmRow(); return }
        val horiz = cfg.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        isHoriz = horiz
        rootL.orientation = if (horiz) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL

        topBar.orientation = if (horiz) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        topBar.gravity = if (horiz) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
        topBar.layoutParams = if (horiz) lp(dp(66), MATCH) else lp(MATCH, WRAP)
        if (horiz) topBar.setPadding(dp(8), dp(14), dp(8), dp(14)) else topBar.setPadding(dp(10), dp(8), dp(8), dp(6))
        topSpacer.layoutParams = if (horiz) lp(1, 0, 1f) else lp(0, 1, 1f)
        fileTv.gravity = Gravity.CENTER
        for (v in listOf(fileTv, ratioBtn, ndBtn, menuBtn)) {
            if (horiz) v.margin(this, t = 8) else v.margin(this, l = if (v === fileTv || v === ratioBtn) 0 else 6)
        }

        holderV.layoutParams = if (horiz) lp(0, MATCH, 1f) else lp(MATCH, 0, 1f)

        controls.removeAllViews()
        val order = if (horiz) listOf(amRow, rrRow, dialHolderV, lensRow) else listOf(rrRow, dialHolderV, lensRow, amRow)
        for (v in order) controls.addView(v, if (v === dialHolderV) lp(MATCH, dp(50)) else lp(MATCH, WRAP))
        controls.layoutParams = if (horiz) lp(dp(264), MATCH) else lp(MATCH, WRAP)
        if (horiz) controls.setPadding(dp(6), 0, dp(4), 0) else controls.setPadding(0, 0, 0, 0)

        bottomBar.orientation = if (horiz) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        bottomBar.gravity = Gravity.CENTER
        bottomBar.layoutParams = if (horiz) lp(dp(96), MATCH) else lp(MATCH, WRAP)
        if (horiz) bottomBar.setPadding(dp(6), dp(22), dp(14), dp(22)) else bottomBar.setPadding(dp(30), dp(6), dp(30), dp(14))
        bSp1.layoutParams = if (horiz) lp(1, 0, 1f) else lp(0, 1, 1f)
        bSp2.layoutParams = if (horiz) lp(1, 0, 1f) else lp(0, 1, 1f)

        for (t in reads) t?.textSize = if (horiz) 14f else 16f
        refreshAmRow()
    }

    /** How far the screen itself is turned (0..3 quarter turns), when the phone rotates the display. */
    @Suppress("DEPRECATION")
    private fun displayIdx(): Int = try {
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
    } catch (e: Exception) { 0 }

    /** Phone turn that the screen hasn't already followed: labels only need to turn by this much. */
    private fun effDeg(): Int = (deviceDeg - (360 - displayIdx() * 90) % 360 + 360) % 360

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyLayout()
        fitViewfinder()
        onDeviceRotated()
    }

    /** AUTO | MANUAL switch and the Drive button. */
    private fun refreshAmRow() {
        amRow.removeAllViews()
        amRow.orientation = if (isHoriz) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (isHoriz) amRow.setPadding(dp(6), dp(4), dp(6), dp(6)) else amRow.setPadding(dp(16), dp(6), dp(16), dp(2))
        val seg = hbox().apply {
            background = roundBg(C.CARD, dp(20).toFloat(), dp(1), 0xFF2A2A2A.toInt())
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        for ((i, name) in listOf("AUTO", "MANUAL").withIndex()) {
            val on = (i == 0) == auto
            val b = label(name, 12f, if (on) C.BG else C.DIM, mono = true, bold = true).apply {
                gravity = Gravity.CENTER
                letterSpacing = 0.06f
                background = if (on) roundBg(C.AMBER, dp(17).toFloat()) else null
                setOnClickListener { setAuto(i == 0) }
            }
            seg.addView(b, lp(0, dp(36), 1f))
        }
        amRow.addView(seg, if (isHoriz) lp(MATCH, WRAP) else lp(0, WRAP, 1f))
        val active = Drive.current(prefs) != 0
        val drive = label("⧉  " + Drive.short(prefs), 12f, if (active) C.BG else C.TEXT, mono = true, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(14), 0)
            minWidth = dp(116)
            background = roundBg(if (active) C.AMBER else C.CARD, dp(21).toFloat(), dp(1), if (active) C.AMBER else C.LINE)
            contentDescription = "Drive mode: " + Drive.NAMES[Drive.current(prefs)]
            setOnClickListener { toggleDrivePanel() }
        }
        if (isHoriz) { amRow.addView(drive, lp(MATCH, dp(40))); drive.margin(this, t = 6) }
        else { amRow.addView(drive, lp(WRAP, dp(42))); drive.margin(this, l = 8) }
    }

    private fun setAuto(on: Boolean) {
        if (on == auto) return
        if (!on) prefs.setB("auto", false) else { saveSettings(); prefs.setB("auto", true) }
        closeDial()
        loadSettings()
        cam.update()
        refreshAll()
        status(if (on) "AUTO · the camera sets everything" else "MANUAL · full control", 1200)
    }

    private fun toggleDrivePanel() {
        if (drivePanel.visibility == View.VISIBLE) { drivePanel.visibility = View.GONE; return }
        stripScroll.visibility = View.GONE
        buildDrivePanel()
        drivePanel.visibility = View.VISIBLE
    }

    private fun buildDrivePanel() {
        drivePanel.removeAllViews()
        val head = hbox()
        val t = vbox()
        t.addView(label("Drive mode", 16f, bold = true))
        t.addView(label("Pick one, then press the shutter", 11f, C.DIM))
        head.addView(t, lp(0, WRAP, 1f))
        head.addView(label("✕", 16f, C.TEXT).apply {
            gravity = Gravity.CENTER; contentDescription = "Close"
            background = roundBg(0, dp(22).toFloat(), dp(1), C.LINE)
            setOnClickListener { drivePanel.visibility = View.GONE }
        }, lp(dp(44), dp(44)))
        drivePanel.addView(head, lp(MATCH, WRAP))

        val cur = Drive.current(prefs)
        for (rowIdx in 0..1) {
            val line = hbox()
            for (k in rowIdx * 3 until rowIdx * 3 + 3) {
                val on = k == cur
                val card = vbox().apply {
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    background = roundBg(if (on) C.AMBER else C.CARD2, dp(12).toFloat(), dp(1), if (on) C.AMBER else 0xFF2A2A2A.toInt())
                    setOnClickListener {
                        val before = wantHiRes()
                        Drive.set(prefs, k); buildDrivePanel(); refreshAmRow(); refreshTop()
                        if (before != wantHiRes()) {
                            openCamera()
                            if (!wantHiRes()) status("${Drive.NAMES[k]} shoots at 12MP", 1800)
                        }
                    }
                }
                card.addView(label(Drive.NAMES[k], 13f, if (on) C.BG else C.TEXT, bold = true))
                card.addView(label(Drive.DESCS[k], 10f, if (on) 0xFF3A3A3A.toInt() else C.DIM2).apply { maxLines = 2 })
                line.addView(card, lp(0, dp(64), 1f)); card.margin(this, l = 3, r = 3)
            }
            drivePanel.addView(line, lp(MATCH, WRAP)); line.margin(this, t = 8)
        }

        fun quick(title: String, key: String, def: Int, labels: List<String>) {
            val row = hbox().apply {
                background = roundBg(C.CARD2, dp(12).toFloat())
                setPadding(dp(10), dp(6), dp(6), dp(6))
            }
            row.addView(label(title, 12f, 0xFFCFCFCF.toInt()), lp(0, WRAP, 1f))
            val v = prefs.i(key, def)
            for (i in labels.indices) {
                if (key == "timer" && i == 0) continue
                val p = pill(labels[i], v == i) { prefs.setI(key, i); buildDrivePanel(); refreshAmRow() }
                p.textSize = 11f; p.minWidth = dp(40); p.minHeight = dp(32)
                row.addView(p); p.margin(this, l = 3)
            }
            drivePanel.addView(row, lp(MATCH, WRAP)); row.margin(this, t = 8)
        }
        when (cur) {
            1 -> {
                quick("Every", "intSec", 2, Opt.INTERVALS.map { "${it}s" })
                quick("Shots", "intShots", 2, Opt.INTERVAL_SHOTS.map { it.toString() })
            }
            2 -> quick("Shots to layer", "multiN", 1, Opt.MULTI_SHOTS.map { it.toString() })
            5 -> quick("Delay", "timer", 2, listOf("Off", "2s", "10s"))
        }

        val btns = hbox()
        val more = pill("More settings", false, mono = false) { startActivity(Intent(this, DriveActivity::class.java)) }
        val done = pill("Done", true, mono = false) { drivePanel.visibility = View.GONE }
        btns.addView(more, lp(0, dp(44), 1f)); more.margin(this, r = 4)
        btns.addView(done, lp(0, dp(44), 1f)); done.margin(this, l = 4)
        drivePanel.addView(btns, lp(MATCH, WRAP)); btns.margin(this, t = 12)
    }

    private fun refreshFocus() {
        val s = cam.s
        val l = cam.lens ?: LensScanner.lensFor(lenses, focal)
        val fixed = (l?.minFocus ?: 0f) <= 0f
        mfWrap.visibility = if (s.focusMode == 2 && !fixed) View.VISIBLE else View.GONE
        focusBox.visibility = if (s.focusMode == 2 && !fixed) View.GONE else View.VISIBLE
        focusBox.text = when {
            fixed -> "FIXED FOCUS"
            s.focusMode == 0 -> "SNAP " + Opt.snapName(s.snapM)
            s.focusMode == 1 -> "AF · tap to focus"
            else -> ""
        }
        gl.peak = s.focusMode == 2 && !fixed
        if (s.focusMode != 1) { overlay.afPoint = null; overlay.invalidate() }
        if (s.focusMode == 2 && l != null && l.minFocus > 0f) {
            val t = 1f - Math.sqrt((s.mfDiopter / l.minFocus).toDouble()).toFloat()
            mfBar.progress = (t * 1000).toInt()
            mfLabel.text = "MF · PEAKING · " + distName(s.mfDiopter)
        }
    }

    private fun distName(d: Float) = if (d <= 0.02f) "∞" else String.format(Locale.US, "%.2fm", 1f / d)

    private fun applyDisplayPrefs() {
        overlay.grid = prefs.b("grid", true)
        overlay.level = prefs.b("level", true)
        histView.visibility = if (prefs.b("hist", true)) View.VISIBLE else View.GONE
        gl.zebra = prefs.b("zebra", false)
        gl.peakCol = Opt.PEAK_RGB[prefs.i("peakCol", 1).coerceIn(0, 3)]
        gl.rotFix = (rotFor(cam.lens) + (4 - displayIdx()) % 4) % 4
        if (prefs.b("lensesChanged", false)) {
            prefs.setB("lensesChanged", false)
            lenses = usableLenses()
            ruler.stops = LensScanner.stops(lenses)
        }
    }

    // ───────────────────────── frame / lenses ─────────────────────────

    private fun cropK(): Float {
        val l = LensScanner.lensFor(lenses, focal) ?: return 1f
        return (l.eq.toFloat() / focal).coerceIn(0.1f, 1f)
    }

    private fun updateFrame() {
        val w = overlay.width; val h = overlay.height
        if (w == 0 || h == 0) return
        // The viewfinder is fixed to the phone, so a landscape photo (phone turned) fills the same
        // screen area as a portrait one; only the labels turn. So the frame never flips here.
        val r = Pipeline.cropRect(w, h, prefs.i("ratio", 0), false, cropK())
        overlay.frame = RectF(r)
        overlay.invalidate()
    }

    private fun setFocal(f: Int) {
        focal = f
        prefs.setI("focal", f)
        ruler.current = f
        val need = LensScanner.lensFor(lenses, f)
        if (need != null && need.key != cam.lens?.key) { overlay.afPoint = null; overlay.invalidate(); openCamera() }
        refreshTop(); refreshLensRow(); refreshFocus(); updateFrame()
    }

    private fun rotTarget(): Float = when (effDeg()) { 90 -> -90f; 180 -> 180f; 270 -> 90f; else -> 0f }

    private fun onDeviceRotated() {
        val target = rotTarget()
        for (v in rotatables) v.animate().rotation(target).setDuration(250).start()
        placeOverlays()
        refreshLensRow()
        updateFrame()
    }

    /** Screen gravity for a corner as the user sees it (0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right). */
    private fun cornerGravity(corner: Int): Int {
        val T = Gravity.TOP; val B = Gravity.BOTTOM; val S = Gravity.START; val E = Gravity.END
        val map = when (effDeg()) {
            90 -> intArrayOf(B or S, T or S, B or E, T or E)
            270 -> intArrayOf(T or E, B or E, T or S, B or S)
            180 -> intArrayOf(B or E, B or S, T or E, T or S)
            else -> intArrayOf(T or S, T or E, B or S, B or E)
        }
        return map[corner]
    }

    /** Keep the viewfinder labels upright and in the right corners, like the phone's own camera. */
    private fun placeOverlays() {
        val m = dp(10)
        for ((v, corner) in listOf(recipeChip to 0, focalTv to 1, focusBox to 2, histView to 3)) {
            val g = cornerGravity(corner)
            val lp = v.layoutParams as? FrameLayout.LayoutParams ?: continue
            lp.gravity = g
            lp.setMargins(m, m, m, m)
            v.layoutParams = lp
            val rot = rotTarget()
            v.rotation = rot
            v.post {
                val w = v.width.toFloat(); val h = v.height.toFloat()
                if (rot == 90f || rot == -90f) {
                    val atStart = (g and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK) == Gravity.START
                    val atTop = (g and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.TOP
                    v.translationX = if (atStart) (h - w) / 2f else (w - h) / 2f
                    v.translationY = if (atTop) (w - h) / 2f else (h - w) / 2f
                } else { v.translationX = 0f; v.translationY = 0f }
            }
        }
        suggestChip.visibility = if (deviceDeg != 0) View.GONE else suggestChip.visibility
    }

    private fun cycleRatio() {
        prefs.setI("ratio", (prefs.i("ratio", 0) + 1) % Opt.RATIOS.size)
        refreshTop(); updateFrame()
    }


    private fun cycleNd() {
        prefs.setI("nd", (prefs.i("nd", 0) + 1) % Opt.ND_STOPS.size)
        refreshTop()
        val nd = Opt.ND_STOPS[prefs.i("nd", 0)]
        if (nd > 0) status("ND$nd · blends ${1 shl nd} frames", 1800)
    }

    // ───────────────────────── exposure ─────────────────────────

    private fun nearestShutter(ns: Long): Long = SHUTTERS.minByOrNull { abs(Math.log(it.toDouble() / ns)) } ?: ns

    private fun cycleMode() {
        val l = cam.lens ?: LensScanner.lensFor(lenses, focal)
        val maxMode = if (l?.manualOk == true) 4 else 1
        val s = cam.s
        val old = s.mode
        s.mode = if (s.mode >= maxMode) 0 else s.mode + 1
        if (old < 2 && s.mode >= 2) s.shutterNs = nearestShutter(meterExp)
        if (maxMode == 1 && old == 1) toast("This camera doesn't allow manual exposure")
        saveSettings(); cam.update(); refreshTop(); refreshReads()
    }

    private fun toggleDial(i: Int) {
        if (dialKey == i) { closeDial(); return }
        if (auto && i != 3) { toast("Automatic in AUTO · switch to MANUAL to change"); return }
        val l = cam.lens ?: LensScanner.lensFor(lenses, focal)
        if ((i == 0 || i == 2) && l?.manualOk != true) { toast("This camera doesn't allow manual shutter / ISO"); return }

        dialKey = i
        buildDial(i)
        dialScroll.visibility = View.VISIBLE
        ruler.visibility = View.INVISIBLE
        refreshReads()
    }

    private fun closeDial() {
        dialKey = -1
        dialScroll.visibility = View.GONE
        ruler.visibility = View.VISIBLE
        refreshReads()
    }

    private fun buildDial(i: Int) {
        dialRow.removeAllViews()
        val s = cam.s
        val pc = cam.physChars
        fun add(text: String, on: Boolean, act: () -> Unit) {
            val p = pill(text, on) { act(); saveSettings(); cam.update(); buildDial(i); refreshTop(); refreshReads() }
            dialRow.addView(p); p.margin(this, l = 3, r = 3)
        }
        when (i) {
            0 -> {
                val range = pc?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                for (v in SHUTTERS) {
                    if (range != null && (v < range.lower || v > range.upper)) continue
                    add(shutterName(v), s.mode >= 2 && s.shutterNs == v) {
                        s.shutterNs = v
                        if (s.mode < 2) s.mode = 2
                    }
                }
            }
            1 -> {
                val l = cam.lens
                if (l != null && l.apertures.size > 1) {
                    for (a in l.apertures) add(String.format(Locale.US, "F%.1f", a), s.aperture == a) { s.aperture = a }
                } else {
                    // Fixed aperture: an aperture *look* — people stay sharp, background blurs on the saved photo.
                    val cur = prefs.f("bokehF", 0f)
                    for (f in Opt.BOKEH_F) {
                        add(if (f == 0f) "Off" else String.format(Locale.US, "F%.1f", f), abs(cur - f) < 0.01f) {
                            prefs.setF("bokehF", f)
                            if (f > 0f) status("Aperture look: blurs the background behind people", 2000)
                        }
                    }
                }
            }
            2 -> {
                val range = pc?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                for (v in ISOS) {
                    if (v > 0 && range != null && (v < range.lower || v > range.upper)) continue
                    add(if (v == 0) "AUTO" else v.toString(), s.iso == v) {
                        s.iso = v
                        if (v > 0 && s.mode != 4) {
                            if (s.mode < 2) s.shutterNs = nearestShutter(meterExp)
                            s.mode = 4
                            toast("Manual mode (M)")
                        }
                    }
                }
            }
            3 -> {
                for (k in -9..9) {
                    val v = k / 3f
                    add(String.format(Locale.US, "%+.1f", v), abs(s.ev - v) < 0.05f) { s.ev = v }
                }
            }
        }
        val done = pill("Done", false) { closeDial() }
        done.setTextColor(C.AMBER)
        dialRow.addView(done); done.margin(this, l = 8)
    }

    override fun onMeter(expNs: Long, iso: Int) {
        if (cam.s.mode < 2) { meterExp = expNs; meterIso = iso }
        refreshReads()
        if (prefs.b("suggest", true)) {
            val now = System.currentTimeMillis()
            if (now - lastSuggest > 3000) {
                lastSuggest = now
                val f = cam.lens?.apertures?.firstOrNull() ?: 1.8f
                val ev = Suggest.ev100(expNs, iso, f)
                val pick = Suggest.pick(store, ev)
                suggested = pick
                if (pick != null && pick.id != store.currentId) {
                    suggestChip.text = "${Suggest.label(ev)} · try ${pick.name}"
                    suggestChip.visibility = View.VISIBLE
                } else suggestChip.visibility = View.GONE
            }
        } else suggestChip.visibility = View.GONE
    }

    // ───────────────────────── focus ─────────────────────────

    private fun cycleFocusMode() {
        val l = cam.lens ?: LensScanner.lensFor(lenses, focal)
        if ((l?.minFocus ?: 0f) <= 0f) { toast("This lens has fixed focus"); return }
        cam.s.focusMode = (cam.s.focusMode + 1) % 3
        cam.clearTapFocus(); overlay.afPoint = null; overlay.invalidate()
        saveSettings(); cam.update(); refreshLensRow(); refreshFocus()
    }

    private fun cycleSnap() {
        if (cam.s.focusMode != 0) return
        val i = (prefs.i("snap", 2) + 1) % Opt.SNAP_M.size
        prefs.setI("snap", i)
        cam.s.snapM = Opt.SNAP_M[i]
        cam.update(); refreshFocus()
    }

    private fun setMf(p: Int) {
        val l = cam.lens ?: return
        val t = p / 1000f
        cam.s.mfDiopter = l.minFocus * (1f - t) * (1f - t)
        mfLabel.text = "MF · PEAKING · " + distName(cam.s.mfDiopter)
        cam.update()
    }

    private fun onViewfinderTap(x: Float, y: Float) {
        if (stripScroll.visibility == View.VISIBLE) { stripScroll.visibility = View.GONE; return }
        if (drivePanel.visibility == View.VISIBLE) { drivePanel.visibility = View.GONE; return }
        if (prefs.b("touchShoot", false)) {
            if (cam.s.focusMode == 1) { focusAt(x, y); ui.postDelayed({ shoot() }, 650) } else shoot()
            return
        }
        if (cam.s.focusMode != 1) return
        focusAt(x, y)
    }

    private fun focusAt(x: Float, y: Float) {
        val l = cam.lens ?: return
        overlay.afPoint = PointF(x, y); overlay.invalidate()
        var u = x / overlay.width; var v = y / overlay.height
        // Undo exactly the turn the viewfinder picture gets (screen rotation + any per-lens
        // rotation fix), so the tapped spot matches the spot in the camera's own picture.
        when (gl.rotFix) {
            1 -> { val t = u; u = v; v = 1f - t }
            2 -> { u = 1f - u; v = 1f - v }
            3 -> { val t = u; u = 1f - v; v = t }
        }
        val (nx, ny) = when (l.sensorOrientation) {
            90 -> Pair(v, 1f - u)
            270 -> Pair(1f - v, u)
            180 -> Pair(1f - u, 1f - v)
            else -> Pair(u, v)
        }
        cam.tapFocus(nx, ny)
    }

    // ───────────────────────── recipes ─────────────────────────

    private fun applyRecipe(r: Recipe, announce: Boolean) {
        store.currentId = r.id
        val lut = Lut.build(r)
        gl.setLut(lut.atlas(), lut.n)
        gl.shade = r.shading * 0.09f
        gl.grain = r.grain * 0.035f
        val slot = store.slotOf(r.id)
        recipeChip.text = (if (slot > 0) "U$slot  " else "") + r.name + "  ▾"
        if (stripScroll.visibility == View.VISIBLE) buildStrip()
        buildSideRecipes()
        if (announce) status(r.name, 900)
    }

    private fun stepRecipe(d: Int) {
        val list = store.list
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.id == store.currentId }
        val n = list[((i + d) % list.size + list.size) % list.size]
        applyRecipe(n, true)
    }

    private fun toggleStrip() {
        if (stripScroll.visibility == View.VISIBLE) { stripScroll.visibility = View.GONE; return }
        buildStrip()
        drivePanel.visibility = View.GONE
        stripScroll.visibility = View.VISIBLE
    }

    private fun buildStrip() {
        strip.removeAllViews()
        for (r in store.list) {
            val on = r.id == store.currentId
            val card = vbox().apply {
                setPadding(dp(6), dp(6), dp(6), dp(6))
                background = roundBg(C.CARD2, dp(10).toFloat(), dp(2), if (on) C.AMBER else 0)
                setOnClickListener { applyRecipe(r, true) }
            }
            card.addView(SwatchView(this, Look.swatches(r)), lp(dp(96), dp(56)))
            card.addView(label(r.name, 11f, C.TEXT, bold = true).apply { setPadding(0, dp(5), 0, 0); maxWidth = dp(96); maxLines = 1 })
            val slot = store.slotOf(r.id)
            card.addView(label(BASES[r.base] + if (slot > 0) "  · U$slot" else "", 9f, if (slot > 0) C.AMBER else C.DIM, mono = true).apply { maxWidth = dp(96); maxLines = 1 })
            strip.addView(card); card.margin(this, r = 8)
        }
        val edit = pill("Edit", false, mono = false) {
            startActivity(Intent(this, RecipeEditActivity::class.java).putExtra("id", store.currentId))
        }
        val all = pill("All recipes", false, mono = false) { startActivity(Intent(this, RecipesActivity::class.java)) }
        val col = vbox().apply { gravity = Gravity.CENTER }
        col.addView(edit); col.addView(all); all.margin(this, t = 6)
        strip.addView(col)
    }

    // ───────────────────────── capture ─────────────────────────

    private fun jpegOri(): Int {
        val l = cam.lens
        val so = l?.sensorOrientation ?: 90
        // Front cameras rotate the other way.
        return if (l?.front == true) (so - deviceDeg + 360) % 360 else (so + deviceDeg) % 360
    }

    private fun meta(): ShotMeta {
        val l = LensScanner.lensFor(lenses, focal)
        val bokeh = if (!auto && l != null && l.apertures.size <= 1) prefs.f("bokehF", 0f) else 0f
        return ShotMeta(
            store.current(), cropK(), prefs.i("ratio", 0), false, focal,
            Pipeline.exifFromDegrees(jpegOri()),
            bokehF = bokeh,
            stamp = prefs.b("stamp", false),
            border = if (prefs.b("borderOn", false)) BorderCfg.from(prefs.s("borderCfg")) else null,
            exposure = listOf(lensLabel(), lastVals[1].removeSuffix("·look").takeIf { it.startsWith("F") }, lastVals[0].takeIf { it.isNotBlank() },
                lastVals[2].removePrefix("A").takeIf { it.isNotBlank() }?.let { "ISO$it" }).filterNotNull().joinToString(" "),
            location = if (prefs.b("gps", false)) Geo.latest else null,
        )
    }

    /** "1× Main", "0.6× Wide", "3× Tele", plus the crop for 28/35/50 (e.g. "1× Main 35mm"). */
    private fun lensLabel(): String {
        val l = LensScanner.lensFor(lenses, focal) ?: return "${focal}mm"
        val short = when { l.name == "Main" -> "Main"; l.name.startsWith("Tele") -> "Tele"; else -> "Wide" }
        return "${l.zoom} $short" + if (focal > l.eq + 1) " ${focal}mm" else ""
    }

    private fun newName() = "VRA_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    private fun quality() = if (prefs.i("quality", 0) == 1) 100 else 95

    private fun shoot() {
        if (intervalOn) { stopInterval(); return }
        if (countdown > 0) { countdown = 0; ui.removeCallbacks(tick); status("Timer cancelled", 900); return }
        if (busy || cam.lens == null) return
        stripScroll.visibility = View.GONE
        val t = Opt.TIMERS[prefs.i("timer", 0).coerceIn(0, Opt.TIMERS.size - 1)]
        if (t > 0) { countdown = t; tickTimer(); return }
        fire()
    }

    private fun tickTimer() {
        if (countdown <= 0) { status("", 1); fire(); return }
        status("⏱  $countdown", 0)
        countdown--
        ui.postDelayed(tick, 1000)
        if (countdown == 0) { ui.removeCallbacks(tick); ui.postDelayed({ status("", 1); fire() }, 1000) }
    }

    private fun fire() {
        if (busy || cam.lens == null) return
        when (prefs.i("drive", 0)) {
            1 -> startInterval()
            2 -> multiShot()
            3 -> expBracket()
            4 -> recipeBracket()
            else -> {
                val nd = Opt.ND_STOPS[prefs.i("nd", 0).coerceIn(0, Opt.ND_STOPS.size - 1)]
                if (nd > 0) ndShot(nd) else singleShot()
            }
        }
    }

    private fun blink() {
        vf.alpha = 0.25f
        vf.animate().alpha(1f).setDuration(180).start()
    }

    private fun singleShot() {
        busy = true
        blink()
        status("Saving…", 0)
        val m = meta(); val name = newName(); val q = quality()
        val withRaw = prefs.b("raw", true)
        cam.capture(jpegOri(), withRaw) { shot -> saver.execute { processShot(shot, m, name, q) } }
    }

    private fun processShot(shot: Shot, m: ShotMeta, name: String, q: Int, keepBusy: Boolean = false) {
        val raw = shot.raw
        var dngOk = false
        if (raw != null) {
            try {
                val ch = shot.rawChars
                val res = shot.rawResult
                if (ch != null && res != null) {
                    val dc = DngCreator(ch, res)
                    dc.setOrientation(m.dngOrientation)
                    dc.setDescription("Veyra · " + m.recipe.name)
                    dngOk = Store.insert(this, "$name.dng", "image/x-adobe-dng") { os -> dc.writeImage(os, raw) } != null
                    dc.close()
                }
            } catch (e: Exception) {
            } finally {
                try { raw.close() } catch (e: Exception) { }
            }
        }
        val jpeg = shot.jpeg
        if (jpeg == null) { ui.post { if (!keepBusy) busy = false; status("Capture failed", 2000) }; return }
        try {
            renderSave(jpeg, m, name, q)
            if (prefs.b("keepOrig", true)) Originals.save(this, name, jpeg)
            ui.post { if (!keepBusy) busy = false; status(if (dngOk) "Saved JPG + DNG" else "Saved", 1200) }
        } catch (e: Throwable) {
            AppLog.add("save failed", e)
            ui.post { if (!keepBusy) busy = false; status("Could not save: " + (e.message ?: "memory"), 2500) }
        }
    }

    /** Camera JPEG → full-size recipe render → blur / stamp / border → saved JPG. */
    private fun renderSave(jpeg: ByteArray, m: ShotMeta, name: String, q: Int) {
        val bmp = Pipeline.decode(jpeg, Pipeline.bigPx) ?: Pipeline.decode(jpeg) ?: throw OutOfMemoryError()
        val out = Pipeline.finish(Pipeline.render(bmp, Pipeline.degrees(Pipeline.exifOrientation(jpeg)), m), m)
        Pipeline.saveJpeg(this, out, name, jpeg, m, q)
        log.put(name, m)
        val th = Pipeline.thumb(out)
        out.recycle()
        ui.post { thumb.setImageBitmap(th) }
    }

    /** Three exposures: 0, −1 and +1 EV (shutter in M with fixed ISO). */
    private fun expBracket() {
        busy = true
        val s = cam.s
        val baseEv = s.ev; val baseSh = s.shutterNs
        val fixedIso = s.mode == 4 && s.iso > 0 && cam.lens?.manualOk == true
        val steps = listOf(0f, -1f, 1f)
        val name = newName(); val q = quality()
        fun shotAt(i: Int) {
            if (i >= steps.size) {
                s.ev = baseEv; s.shutterNs = baseSh; cam.update()
                busy = false; status("Bracket saved · 3 photos", 1500); return
            }
            val d = steps[i]
            if (fixedIso) s.shutterNs = (baseSh * Math.pow(2.0, d.toDouble())).toLong() else s.ev = baseEv + d
            cam.update()
            ui.postDelayed({
                blink()
                status("Bracket ${i + 1}/3 · ${if (d > 0) "+" else ""}${d.toInt()} EV", 0)
                val m = meta()
                cam.capture(jpegOri(), prefs.b("raw", true)) { shot ->
                    saver.execute {
                        processShot(shot, m, "${name}_${i + 1}", q, keepBusy = true)
                        ui.post { shotAt(i + 1) }
                    }
                }
            }, if (i == 0) 0L else 500L)
        }
        shotAt(0)
    }

    /** One press, the same photo saved in three recipes. */
    private fun recipeBracket() {
        busy = true
        blink()
        status("Recipe bracket…", 0)
        val looks = mutableListOf(store.current())
        for (sl in 1..3) store.byId(store.slot(sl))?.let { if (looks.none { x -> x.id == it.id }) looks.add(it) }
        for (r in store.list) if (looks.size < 3 && looks.none { it.id == r.id }) looks.add(r)
        val base = meta(); val name = newName(); val q = quality()
        cam.capture(jpegOri(), prefs.b("raw", true)) { shot ->
            saver.execute {
                processShot(shot, base.copy(recipe = looks[0]), name, q, keepBusy = true)
                val jpeg = shot.jpeg
                if (jpeg != null) {
                    for (k in 1 until min(3, looks.size)) {
                        try { renderSave(jpeg, base.copy(recipe = looks[k]), "${name}_${k + 1}", q) } catch (e: Throwable) { }
                    }
                }
                ui.post { busy = false; status("Saved ${min(3, looks.size)} looks: " + looks.take(3).joinToString(", ") { it.name }, 2200) }
            }
        }
    }

    private fun finishStack(stack: Stacker, m: ShotMeta, name: String, q: Int) {
        try {
            val bmp = stack.result()
            if (bmp == null) { ui.post { busy = false; shutter.recording = false; status("Nothing captured", 1500) }; return }
            val out = Pipeline.finish(Pipeline.render(bmp, stack.rot, m), m)
            Pipeline.saveJpeg(this, out, name, stack.firstJpeg, m, q)
            log.put(name, m)
            val th = Pipeline.thumb(out)
            out.recycle()
            ui.post {
                busy = false; shutter.recording = false
                multiImg.visibility = View.GONE
                thumb.setImageBitmap(th); status("Saved", 1500)
            }
        } catch (e: Throwable) {
            AppLog.add("stack save failed", e)
            ui.post { busy = false; shutter.recording = false; status("Could not save: " + (e.message ?: "memory"), 2500) }
        }
    }

    /** Imitation ND: many short frames averaged, so motion blurs like a slow shutter. */
    private fun ndShot(stops: Int) {
        busy = true
        blink()
        val n = 1 shl stops
        val m = meta(); val name = newName(); val q = quality(); val ori = jpegOri()
        val stack = Stacker()
        fun next(i: Int) {
            cam.capture(ori, false) { shot ->
                saver.execute {
                    val j = shot.jpeg
                    if (j != null) stack.addAverage(j, align = true)
                    ui.post { status("ND$stops · ${i + 1}/$n", 0) }
                    if (j != null && i + 1 < n) next(i + 1) else finishStack(stack, m, name, q)
                }
            }
        }
        status("ND$stops · 0/$n", 0)
        next(0)
    }

    private fun startInterval() {
        intervalOn = true
        shutter.recording = true
        intervalStack = Stacker()
        intervalShots = 0
        intervalFails = 0
        intervalMeta = meta()
        intervalName = newName()
        val total = Opt.INTERVAL_SHOTS[prefs.i("intShots", 2).coerceIn(0, Opt.INTERVAL_SHOTS.size - 1)]
        val gap = Opt.INTERVALS[prefs.i("intSec", 2).coerceIn(0, Opt.INTERVALS.size - 1)] * 1000L
        intervalStep(total, gap)
    }

    private fun intervalStep(total: Int, gap: Long) {
        if (!intervalOn) return
        cam.capture(jpegOri(), false) { shot ->
            saver.execute {
                val j = shot.jpeg
                val stack = intervalStack
                if (j != null && stack != null) stack.addLighten(j)
                ui.post {
                    if (j == null) {
                        intervalFails++
                        AppLog.add("interval frame failed ($intervalFails)")
                        if (intervalFails >= 3 && intervalOn) {
                            status("Camera stopped responding · saving what was captured", 2500)
                            stopInterval(); return@post
                        }
                    } else intervalFails = 0
                    if (intervalOn) {
                        intervalShots++
                        status("Interval composite · $intervalShots/$total · tap to stop", 0)
                        if (intervalShots >= total) stopInterval() else ui.postDelayed({ intervalStep(total, gap) }, gap)
                    }
                }
            }
        }
    }

    private fun stopInterval() {
        if (!intervalOn) return
        intervalOn = false
        shutter.recording = false
        val stack = intervalStack ?: return
        val m = intervalMeta ?: return
        intervalStack = null
        busy = true
        status("Saving composite…", 0)
        val name = intervalName; val q = quality()
        saver.execute { finishStack(stack, m, name, q) }
    }

    private fun multiShot() {
        busy = true
        blink()
        val total = Opt.MULTI_SHOTS[prefs.i("multiN", 1).coerceIn(0, Opt.MULTI_SHOTS.size - 1)]
        if (multi == null) { multi = Stacker(); multiMeta = meta(); multiName = newName() }
        val stack = multi ?: return
        val m = multiMeta ?: return
        val name = multiName; val q = quality()
        cam.capture(jpegOri(), false) { shot ->
            saver.execute {
                val j = shot.jpeg
                if (j != null) stack.addAverage(j)
                if (stack.count >= total) {
                    ui.post { multi = null; status("Saving multi-exposure…", 0) }
                    finishStack(stack, m, name, q)
                } else {
                    val prev = stack.result(8)?.let { rotate(it, stack.rot) }
                    ui.post {
                        busy = false
                        if (prev != null) { multiImg.setImageBitmap(prev); multiImg.visibility = View.VISIBLE }
                        status("Multi-exposure ${stack.count}/$total · hold shutter to cancel", 0)
                    }
                }
            }
        }
    }

    private fun cancelMulti() {
        if (multi == null) return
        multi = null
        multiImg.visibility = View.GONE
        status("Multi-exposure cancelled", 1200)
    }

    private fun rotate(b: Bitmap, deg: Int): Bitmap {
        if (deg % 360 == 0) return b
        val m = Matrix(); m.postRotate(deg.toFloat())
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    private fun loadLastThumb() {
        saver.execute {
            try {
                val first = Store.list(this).firstOrNull { it.mime == "image/jpeg" } ?: return@execute
                val b: Bitmap? = if (Build.VERSION.SDK_INT >= 29) {
                    contentResolver.loadThumbnail(first.uri, Size(200, 200), null)
                } else {
                    MediaStore.Images.Thumbnails.getThumbnail(contentResolver, first.id, MediaStore.Images.Thumbnails.MINI_KIND, null)
                }
                if (b != null) ui.post { thumb.setImageBitmap(b) }
            } catch (e: Exception) { }
        }
    }

    // ───────────────────────── keys, sensors, status ─────────────────────────

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val vol = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if ((vol && prefs.b("volShutter", true)) || keyCode == KeyEvent.KEYCODE_CAMERA) {
            if (event.repeatCount == 0) shoot()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_FOCUS) {
            if (cam.s.focusMode == 1) onViewfinderTap(overlay.width / 2f, overlay.height / 2f)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** False while the phone lies nearly flat (screen facing up or down): ignore turns then. */
    @Volatile private var uprightEnough = true

    override fun onSensorChanged(e: SensorEvent) {
        val ax = e.values[0]; val ay = e.values[1]; val az = e.values[2]
        val g = Math.sqrt((ax * ax + ay * ay + az * az).toDouble())
        uprightEnough = g > 0 && Math.abs(az) / g < 0.8
        val angle = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
        val nearest = Math.round(angle / 90f) * 90f
        val residual = angle - nearest
        roll = roll * 0.8f + residual * 0.2f
        if (overlay.level) { overlay.roll = roll; overlay.invalidate() }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onCameraReady(lens: Lens, previewSize: Size) {
        gl.bufW = previewSize.width
        gl.bufH = previewSize.height
        lastPreview = previewSize
        // Match the viewfinder to the real stream shape so nothing is stretched.
        fitViewfinder()
        AppLog.add("ready ${lens.key} ${lens.eq}mm preview ${previewSize.width}x${previewSize.height} raw=${cam.rawActive} hires=${cam.hiResActive} zoomFallback=${cam.zoomFallback}")
        refreshAll()
    }

    override fun onCameraError(msg: String) { AppLog.add("camera error: $msg"); status(msg, 3500) }

    /** The phone wouldn't let us open this lens at all: hide it and go back to the main camera. */
    override fun onLensFailed(lens: Lens) {
        AppLog.add("lens failed ${lens.key} ${lens.eq}mm")
        val main = lenses.firstOrNull { it.name == "Main" }
        if (main == null || lens.key == main.key || lenses.size <= 1) {
            status("This camera could not start", 3500)
            return
        }
        prefs.setS("blocked", (blocked() + lens.key).joinToString(","))
        lenses = lenses.filter { it.key != lens.key }
        ruler.stops = LensScanner.stops(lenses)
        status("${lens.name} (${lens.eq}mm) is locked by the phone maker · using Main", 4000)
        setFocal(main.eq)
    }

    private fun status(msg: String, ms: Long) {
        statusTv.text = msg
        statusTv.visibility = View.VISIBLE
        ui.removeCallbacks(hideStatus)
        if (ms > 0) ui.postDelayed(hideStatus, ms)
    }

    private fun toast(msg: String) = status(msg, 2200)
}
