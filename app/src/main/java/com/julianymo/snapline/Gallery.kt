package com.julianymo.snapline

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.exifinterface.media.ExifInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

private fun Activity.loadThumb(item: Store.Item, px: Int): Bitmap? = try {
    if (Build.VERSION.SDK_INT >= 29) contentResolver.loadThumbnail(item.uri, Size(px, px), null)
    else MediaStore.Images.Thumbnails.getThumbnail(contentResolver, item.id, MediaStore.Images.Thumbnails.MINI_KIND, null)
} catch (e: Exception) { null }

// ───────────────────────── Gallery grid ─────────────────────────

class GalleryActivity : Activity() {
    private val pool = Executors.newFixedThreadPool(3)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        body = screen("Gallery")
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_MEDIA_IMAGES), 3)
        } else if (Build.VERSION.SDK_INT < 33 && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 3)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    override fun onResume() { super.onResume(); render() }
    override fun onDestroy() { super.onDestroy(); pool.shutdownNow() }

    private fun render() {
        body.removeAllViews()
        val all = Store.list(this)
        val names = all.map { it.name }.toSet()
        val photos = all.filter { it.mime == "image/jpeg" }
        body.addView(label("${photos.size} photos · DCIM/Veyra", 12f, C.DIM, mono = true).apply { setPadding(0, 0, 0, dp(10)) })
        if (photos.isEmpty()) {
            body.addView(label("No photos yet. Take one with the shutter button.", 14f, C.DIM2).apply { setPadding(0, dp(40), 0, 0); gravity = Gravity.CENTER })
            return
        }
        val size = (resources.displayMetrics.widthPixels - dp(36 + 8)) / 3
        for (chunk in photos.chunked(3)) {
            val line = hbox()
            for (item in chunk) {
                val cell = FrameLayout(this)
                val iv = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(C.CARD)
                    setOnClickListener {
                        startActivity(Intent(this@GalleryActivity, ViewerActivity::class.java)
                            .putExtra("uri", item.uri.toString()).putExtra("name", item.name))
                    }
                }
                cell.addView(iv, FrameLayout.LayoutParams(size, size))
                if (names.contains(item.name.substringBeforeLast('.') + ".dng")) {
                    cell.addView(label("RAW", 9f, C.BG, mono = true, bold = true).apply {
                        background = roundBg(C.AMBER, dp(4).toFloat()); setPadding(dp(4), dp(1), dp(4), dp(1))
                    }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(4), dp(4), 0) })
                }
                line.addView(cell); cell.margin(this, r = 4, b = 4)
                pool.execute {
                    val b = loadThumb(item, 300)
                    if (b != null) ui.post { iv.setImageBitmap(b) }
                }
            }
            body.addView(line)
        }
    }
}

// ───────────────────────── Photo viewer ─────────────────────────

class ViewerActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var uri: Uri
    private lateinit var name: String
    private lateinit var image: ImageView
    private lateinit var info: TextView
    private lateinit var body: LinearLayout
    private var original: Bitmap? = null
    private var redone: Bitmap? = null
    private var redoneRecipe: Recipe? = null
    private var showingOriginal = false
    private var dng: Store.Item? = null
    private lateinit var saveBtn: TextView
    private lateinit var compareBtn: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uri = Uri.parse(intent.getStringExtra("uri") ?: run { finish(); return })
        name = intent.getStringExtra("name") ?: ""
        body = screen(name.substringBeforeLast('.'))
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(0xFF000000.toInt()) }
        body.addView(image, lp(MATCH, (resources.displayMetrics.heightPixels * 0.5f).toInt()))
        info = label("", 12f, 0xFFCFCFCF.toInt(), mono = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(4)) }
        body.addView(info, lp(MATCH, WRAP))

        val base = name.substringBeforeLast('.')
        dng = Store.list(this).firstOrNull { it.name == "$base.dng" }

        val canRedo = dng != null || Originals.has(this, base)
        body.addView(sectionTitle(if (canRedo) "Re-apply recipe" else "Re-apply recipe (no RAW or original kept)"))
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val strip = hbox()
        scroll.addView(strip)
        val store = RecipeStore(this)
        for (r in store.list) {
            val card = vbox().apply {
                setPadding(dp(5), dp(5), dp(5), dp(5))
                background = roundBg(C.CARD, dp(10).toFloat())
                setOnClickListener { reapply(r) }
            }
            card.addView(SwatchView(this, Look.swatches(r)), lp(dp(80), dp(44)))
            card.addView(label(r.name, 11f).apply { maxWidth = dp(80); maxLines = 1; setPadding(0, dp(4), 0, 0) })
            strip.addView(card); card.margin(this, r = 8)
        }
        body.addView(scroll, lp(MATCH, WRAP))

        val row = hbox()
        compareBtn = pill("Before / after", false, mono = false) { toggleCompare() }
        saveBtn = pill("Save as new photo", true, mono = false) { saveRedone() }
        compareBtn.visibility = View.GONE; saveBtn.visibility = View.GONE
        row.addView(compareBtn); row.addView(saveBtn); saveBtn.margin(this, l = 8)
        body.addView(row, lp(MATCH, WRAP)); row.margin(this, t = 10)

        val actions = hbox()
        fun action(t: String, color: Int, act: () -> Unit) {
            val a = label(t, 12f, color).apply {
                gravity = Gravity.CENTER
                background = roundBg(C.CARD, dp(12).toFloat())
                setOnClickListener { act() }
            }
            actions.addView(a, lp(0, dp(56), 1f)); a.margin(this, l = 3, r = 3)
        }
        action("Border", C.AMBER) {
            startActivity(Intent(this, BorderEditActivity::class.java).putExtra("uri", uri.toString()).putExtra("name", name))
        }
        action("Share", C.TEXT) { share() }
        action("Edit in…", C.AMBER) { editIn() }
        action("Delete", C.RED) { confirmDelete() }
        body.addView(actions, lp(MATCH, WRAP)); actions.margin(this, t = 14)

        worker.execute {
            val b = decodeUri(uri, 2400)
            val text = exifLine()
            ui.post { original = b; image.setImageBitmap(b); info.text = text }
        }
    }

    override fun onDestroy() { super.onDestroy(); worker.shutdownNow() }

    private fun decodeUri(u: Uri, maxSide: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
        var ss = 1
        while (maxOf(o.outWidth, o.outHeight) / ss > maxSide) ss *= 2
        contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = ss }) }
    } catch (e: Throwable) { null }

    private fun exifLine(): String = try {
        contentResolver.openInputStream(uri)?.use { s ->
            val e = ExifInterface(s)
            val parts = mutableListOf<String>()
            e.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)?.let { parts.add("${it}mm") }
            e.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let { parts.add(String.format(Locale.US, "F%.1f", it)) }
            e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let { parts.add(MainActivity.shutterName((it * 1e9).toLong())) }
            e.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { parts.add("ISO $it") }
            val desc = e.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)?.removePrefix("Veyra recipe: ")
            parts.joinToString("  ·  ") + if (desc != null) "\n$desc" else ""
        } ?: ""
    } catch (e: Exception) { "" }

    private fun reapply(r: Recipe) {
        val d = dng
        val base = name.substringBeforeLast('.')
        if (d == null && !Originals.has(this, base)) {
            Toast.makeText(this, "This photo has no RAW or kept original to re-render from", Toast.LENGTH_SHORT).show()
            return
        }
        info.text = "Rendering ${r.name}…"
        worker.execute {
            try {
                val log = ShotLog(this).get(base)
                var src: Bitmap? = null
                var ori = ExifInterface.ORIENTATION_NORMAL
                var from = "RAW"
                // 1) the DNG, if this phone can decode RAW
                if (d != null) {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(d.uri)?.use { BitmapFactory.decodeStream(it, null, o) }
                    if (o.outWidth > 0) {
                        var ss = 1
                        while (o.outWidth.toLong() * o.outHeight / (ss * ss) > Pipeline.safePx) ss *= 2
                        src = contentResolver.openInputStream(d.uri)?.use {
                            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = ss; inPreferredConfig = Bitmap.Config.ARGB_8888 })
                        }
                        ori = log?.optInt("dngOri", -1)?.takeIf { it > 0 }
                            ?: (contentResolver.openInputStream(d.uri)?.use { Pipeline.exifOrientation(it) } ?: ExifInterface.ORIENTATION_NORMAL)
                    }
                }
                // 2) otherwise the camera's untouched JPEG that Veyra kept
                if (src == null) {
                    val bytes = Originals.get(this, base)
                    if (bytes != null) {
                        src = Pipeline.decode(bytes)
                        ori = Pipeline.exifOrientation(bytes)
                        from = "original"
                    }
                }
                val bmp = src
                if (bmp == null) {
                    ui.post { info.text = "Can't re-render on this phone — open the DNG in Film Desk or Lightroom." }
                    return@execute
                }
                val meta = ShotMeta(
                    r,
                    (log?.optDouble("cropK", 1.0) ?: 1.0).toFloat(),
                    log?.optInt("ratio", 0) ?: 0,
                    log?.optBoolean("flip", false) ?: false,
                    log?.optInt("focal", 0) ?: 0,
                    ori
                )
                val out = Pipeline.render(bmp, Pipeline.degrees(ori), meta)
                ui.post {
                    redone?.recycle()
                    redone = out; redoneRecipe = r; showingOriginal = false
                    image.setImageBitmap(out)
                    info.text = "${r.name} · rendered from $from · not saved yet"
                    compareBtn.visibility = View.VISIBLE; saveBtn.visibility = View.VISIBLE
                }
            } catch (e: Throwable) {
                ui.post { info.text = "Could not render: " + (e.message ?: "out of memory") }
            }
        }
    }

    private fun toggleCompare() {
        showingOriginal = !showingOriginal
        image.setImageBitmap(if (showingOriginal) original else redone)
        info.text = if (showingOriginal) "Before (saved photo)" else "After · ${redoneRecipe?.name ?: ""}"
    }

    private fun saveRedone() {
        val b = redone ?: return
        val r = redoneRecipe ?: return
        val log = ShotLog(this).get(name.substringBeforeLast('.'))
        val meta = ShotMeta(r, 1f, 0, false, log?.optInt("focal", 0) ?: 0, ExifInterface.ORIENTATION_NORMAL)
        val newName = name.substringBeforeLast('.') + "_" + r.name.replace(Regex("[^A-Za-z0-9]"), "") + "_" +
            SimpleDateFormat("HHmmss", Locale.US).format(Date())
        saveBtn.visibility = View.GONE
        worker.execute {
            val orig = try { contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (e: Exception) { null }
            val saved = Pipeline.saveJpeg(this, b, newName, orig, meta, 95)
            ui.post { Toast.makeText(this, if (saved != null) "Saved $newName.jpg" else "Could not save", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun share() {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Share photo"))
    }

    private fun editIn() {
        val target = dng?.uri ?: uri
        val mime = if (dng != null) "image/x-adobe-dng" else "image/jpeg"
        val i = Intent(Intent.ACTION_EDIT).apply {
            setDataAndType(target, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        try { startActivity(Intent.createChooser(i, "Edit with (e.g. Film Desk)")) }
        catch (e: Exception) { Toast.makeText(this, "No editing app found", Toast.LENGTH_SHORT).show() }
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle("Delete this photo?")
            .setMessage(if (dng != null) "The JPG and its RAW (DNG) file will be deleted." else "The photo will be deleted.")
            .setPositiveButton("Delete") { _, _ -> delete() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun delete() {
        val uris = listOfNotNull(uri, dng?.uri)
        try {
            for (u in uris) contentResolver.delete(u, null, null)
            finish()
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 30) {
                val pi = MediaStore.createDeleteRequest(contentResolver, uris)
                startIntentSenderForResult(pi.intentSender, 7, null, 0, 0, 0)
            } else Toast.makeText(this, "Delete it from your gallery app", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7 && resultCode == RESULT_OK) finish()
    }
}
