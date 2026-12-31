package com.home.umbra

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Quick Settings tile: the main switch, or a way into the app while Shizuku is not ready. */
class DarkTile : TileService() {
    private var watch: Job? = null

    override fun onStartListening() {
        watch = CoroutineScope(Dispatchers.Main).launch { umbra.state.collect(::show) }
    }

    override fun onStopListening() {
        watch?.cancel()
        watch = null
    }

    override fun onClick() {
        val state = umbra.state.value
        if (state.loaded) umbra.setMaster(!state.master) else unlockAndRun(::openApp)
    }

    private fun show(state: UiState) {
        val tile = qsTile ?: return
        tile.state = if (state.loaded && state.master) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (state.loaded) null else getString(R.string.tile_needs_shizuku)
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(intent)
        }
    }
}
