package io.github.panictitan.offlinelens.qs

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.panictitan.offlinelens.MainActivity
import io.github.panictitan.offlinelens.R

/**
 * Android Quick Settings Tile for instant one-tap launch into OfflineLens's landing screen
 * (with both Pick Photo and Take Photo ready, clearing any previously loaded photo).
 */
class OfflineLensTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.label = getString(R.string.app_name)
        tile.contentDescription = getString(R.string.qs_tile_content_desc)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qs_offlinelens)
        tile.state = Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(R.string.qs_tile_subtitle)
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { launchOfflineLensLanding() }
        } else {
            launchOfflineLensLanding()
        }
    }

    private fun launchOfflineLensLanding() {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_OPEN_LANDING
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQUEST_CODE_OPEN_LANDING,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(launchIntent)
        }
    }

    companion object {
        const val ACTION_OPEN_LANDING = "io.github.panictitan.offlinelens.action.OPEN_LANDING"
        private const val REQUEST_CODE_OPEN_LANDING = 4101
    }
}
