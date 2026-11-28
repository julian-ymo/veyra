package com.julianymo.snapline

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small on-phone log + crash catcher, so problems can be sent to the developer in one tap. */
object AppLog {
    private var dir: File? = null

    fun init(ctx: Context) {
        if (dir != null) return
        dir = ctx.filesDir
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter(); e.printStackTrace(PrintWriter(sw))
                File(ctx.filesDir, "crash.txt").writeText(stamp() + " crash on thread " + t.name + "\n" + sw.toString())
            } catch (x: Throwable) { }
            previous?.uncaughtException(t, e)
        }
    }

    private fun stamp() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    @Synchronized
    fun add(msg: String, e: Throwable? = null) {
        val d = dir ?: return
        try {
            val f = File(d, "log.txt")
            val extra = if (e != null) " | " + e.javaClass.simpleName + ": " + (e.message ?: "") else ""
            val lines = (if (f.exists()) f.readLines() else emptyList()) + (stamp() + "  " + msg + extra)
            f.writeText(lines.takeLast(200).joinToString("\n"))
        } catch (x: Throwable) { }
    }

    fun crash(ctx: Context): String? = File(ctx.filesDir, "crash.txt").takeIf { it.exists() }?.readText()
    fun clearCrash(ctx: Context) { File(ctx.filesDir, "crash.txt").delete() }

    /** Everything useful for fixing a problem: phone, cameras, settings, recent log, last crash. */
    fun report(ctx: Context): String {
        val sb = StringBuilder()
        val ver = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "?" }
        sb.append("Veyra ").append(ver).append('\n')
        sb.append("Phone: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" · Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("Memory limit: ").append(Runtime.getRuntime().maxMemory() / (1024 * 1024)).append(" MB\n\nCameras:\n")
        try {
            for (l in LensScanner.scan(ctx)) {
                sb.append("  ").append(l.key).append("  ").append(l.eq).append("mm ").append(l.mp).append("/").append(l.maxMp).append("MP")
                    .append(" sensor=").append(l.sensorOrientation)
                    .append(if (l.rawOk) " RAW" else "").append(if (l.manualOk) " MANUAL" else "")
                    .append(if (l.hiResOk) " HIRES" else "").append(if (l.front) " FRONT" else "")
                    .append(" apertures=").append(l.apertures.joinToString("/")).append('\n')
            }
        } catch (e: Throwable) { sb.append("  (scan failed: ").append(e.message).append(")\n") }
        sb.append(sizes(ctx))
        val p = Prefs(ctx)
        sb.append("\nSettings: auto=").append(p.b("auto", true)).append(" vfRot=").append(p.i("vfRot", 0))
            .append(" blocked=").append(p.s("blocked") ?: "").append(" hiRes=").append(p.b("hiRes", true)).append('\n')
        val log = File(ctx.filesDir, "log.txt")
        if (log.exists()) sb.append("\nRecent log:\n").append(log.readLines().takeLast(60).joinToString("\n")).append('\n')
        crash(ctx)?.let { sb.append("\nLast crash:\n").append(it.take(6000)).append('\n') }
        return sb.toString()
    }

    /** Photo sizes each back camera offers (normal / "high resolution" / Android 12 max-res),
     *  plus camera ids the phone hides from the list — to see where 50MP+ lives on a phone. */
    private fun sizes(ctx: Context): String {
        val sb = StringBuilder("\nPhoto sizes:\n")
        try {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            val listed = cm.cameraIdList.toSet()
            fun mp(a: Array<android.util.Size>?) = a?.maxByOrNull { it.width.toLong() * it.height }?.let { "${it.width}x${it.height}" } ?: "-"
            val probe = (listed + (0..63).map { it.toString() }).distinct()
            for (id in probe) {
                val ch = try { cm.getCameraCharacteristics(id) } catch (e: Throwable) { continue }
                val facing = ch.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)
                val map = ch.get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val jpg = android.graphics.ImageFormat.JPEG
                sb.append("  id ").append(id).append(if (id in listed) "" else " (hidden)")
                    .append(if (facing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK) " back" else " front/ext")
                    .append(" normal=").append(mp(map?.getOutputSizes(jpg)))
                    .append(" highRes=").append(mp(map?.getHighResolutionOutputSizes(jpg)))
                if (Build.VERSION.SDK_INT >= 31) {
                    val mm = ch.get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                    sb.append(" maxRes=").append(mp(mm?.getOutputSizes(jpg)))
                }
                sb.append('\n')
            }
        } catch (e: Throwable) { sb.append("  (failed: ").append(e.message).append(")\n") }
        return sb.toString()
    }
}
