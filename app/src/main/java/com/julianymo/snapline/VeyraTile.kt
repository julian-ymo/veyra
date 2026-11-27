package com.julianymo.snapline

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService

/** Quick Settings tile that opens Veyra straight into the camera. */
class VeyraTile : TileService() {
    override fun onClick() {
        super.onClick()
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        } else {
            openOld(i)
        }
    }

    @Suppress("DEPRECATION")
    private fun openOld(i: Intent) {
        startActivityAndCollapse(i)
    }
}
