package com.anywatch.services

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.anywatch.ui.MainActivity

@RequiresApi(Build.VERSION_CODES.N)
class AnywatchTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            label = "Anywatch"
            state = if (AnywatchForegroundService.isRunning.value) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        AnywatchForegroundService.start(applicationContext)

        if (Settings.canDrawOverlays(this)) {
            // Collapse Quick Settings panel via a lightweight trampolining activity intent,
            // or directly open the overlay picker after unlocking.
            val intent = Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_PICKER_AND_FINISH
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            collapseAndStart(intent)
        } else {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            collapseAndStart(intent)
        }
    }

    @Suppress("DEPRECATION")
    private fun collapseAndStart(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                101,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            startActivityAndCollapse(intent)
        }
    }
}
