package com.home.umbra

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.annotation.RequiresApi

/**
 * An app with a light page asks for a black clock and battery. When the system darkens that page they stay black, and
 * cannot be seen. Of all windows that are not an app's own page, the status bar only heeds those that dim what is behind
 * them. So this puts an empty one there that dims by nothing at all. It cannot be seen and takes no touches.
 */
@RequiresApi(31)
class BarIcons(private val context: Context) : IBarIcons.Stub() {
    private val main = Handler(Looper.getMainLooper())
    private val windows = context.getSystemService(WindowManager::class.java)
    private var strip: View? = null

    override fun setLight(on: Boolean) { main.post { runCatching { if (on) add() else remove() }.onFailure { Log.w("Umbra", "bar icons", it) } } }

    private fun add() {
        if (strip != null) return
        val view = object : View(context) {
            override fun onConfigurationChanged(new: Configuration?) { if (isAttachedToWindow) windows.updateViewLayout(this, params()) }
        }
        windows.addView(view, params())
        strip = view
    }

    private fun remove() {
        strip?.let(windows::removeViewImmediate)
        strip = null
    }

    @SuppressLint("InternalInsetResource", "DiscouragedApi") // There is no window yet that could be asked for its insets
    private fun params(): LayoutParams {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val height = if (id != 0) context.resources.getDimensionPixelSize(id) else (24 * context.resources.displayMetrics.density).toInt()
        val flags = LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            LayoutParams.FLAG_LAYOUT_NO_LIMITS or LayoutParams.FLAG_DIM_BEHIND
        return LayoutParams(LayoutParams.MATCH_PARENT, height, LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP
            dimAmount = 0f
            alpha = .5f // Touches do not pass through windows that could hide something
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "Umbra bar icons"
        }
    }
}
