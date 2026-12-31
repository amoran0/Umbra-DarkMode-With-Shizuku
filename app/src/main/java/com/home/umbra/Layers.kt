package com.home.umbra

import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import androidx.annotation.RequiresApi
import java.nio.ByteOrder

/**
 * What the system's compositor does here: it sends a live copy of the display to a [Lens] and puts the result on top.
 * The result takes no touches and vanishes with the process that made it. It is left out of every copy of the display,
 * as the copy would contain itself otherwise. So screenshots and recordings show the app as it was.
 */
@SuppressLint("BlockedPrivateApi", "PrivateApi") // The rule is for app processes. This runs in the one that Shizuku starts
@RequiresApi(29)
class Layers(private val width: Int, private val height: Int) {
    private val transaction = SurfaceControl.Transaction()
    // Not declared opaque, although it is: the compositor would find the app hidden and not take its frames any more
    private val result = SurfaceControl.Builder().setName("Umbra").setBufferSize(width, height).setFormat(PixelFormat.RGBA_8888).also {
        if (Build.VERSION.SDK_INT <= 30) {
            SurfaceControl.Builder::class.java.getMethod("setMetadata", Int::class.java, Int::class.java).invoke(it, WINDOW_TYPE, DONT_SCREENSHOT)
        }
    }.build()
    /** For windows that may not be copied, such as those of banks. The photos are inverted here as well. */
    private val plain by lazy { container("Umbra plain").also { mirror(it); hidden("setColorTransform", SurfaceControl::class.java, FloatArray::class.java, FloatArray::class.java).invoke(transaction, it, INVERT, OFFSET) } }
    private var plainUsed = false
    private var virtual: VirtualDisplay? = null
    private var token: IBinder? = null

    /** Where the lens draws. */
    val output = Surface(result)

    init {
        setStack.invoke(transaction, result, 0)
        letTouchesThrough(result)
        if (Build.VERSION.SDK_INT >= 31) hidden("setSkipScreenshot", SurfaceControl::class.java, Boolean::class.java).invoke(transaction, result, true)
        transaction.setLayer(result, TOP).setVisibility(result, false).apply()
    }

    /** Starts sending the display to [input]. */
    fun connect(input: Surface, width: Int = this.width, height: Int = this.height) {
        if (Build.VERSION.SDK_INT >= 34) {
            virtual = DisplayManager::class.java.getMethod("createVirtualDisplay", String::class.java, Int::class.java, Int::class.java, Int::class.java, Surface::class.java)
                .invoke(null, "Umbra", width, height, 0, input) as VirtualDisplay? ?: error("No virtual display")
            return
        }
        val made = SurfaceControl::class.java.getMethod("createDisplay", String::class.java, Boolean::class.java).invoke(null, "Umbra", false) as IBinder
        token = made
        val all = Rect(0, 0, width, height)
        hidden("setDisplaySurface", IBinder::class.java, Surface::class.java).invoke(transaction, made, input)
        hidden("setDisplayProjection", IBinder::class.java, Int::class.java, Rect::class.java, Rect::class.java).invoke(transaction, made, 0, all, all)
        hidden("setDisplayLayerStack", IBinder::class.java, Int::class.java).invoke(transaction, made, 0)
        transaction.apply()
    }

    /** Stops the copy, which costs power. */
    fun disconnect() {
        virtual?.release()
        virtual = null
        token?.let { SurfaceControl::class.java.getMethod("destroyDisplay", IBinder::class.java).invoke(null, it) }
        token = null
    }

    private fun mirror(holder: SurfaceControl) {
        val copy = SurfaceControl::class.java.getConstructor().newInstance()
        val done = windowManager.javaClass.getMethod("mirrorDisplay", Int::class.java, SurfaceControl::class.java).invoke(windowManager, 0, copy)
        check(done == true && copy.isValid) { "The display cannot be mirrored" }
        setStack.invoke(transaction, holder, 0)
        letTouchesThrough(holder)
        transaction.setLayer(holder, TOP).setVisibility(holder, false).reparent(copy, holder).setVisibility(copy, true)
    }

    fun show(result: Boolean, plain: Boolean = false, alpha: Float = 1f) {
        transaction.setVisibility(this.result, result).setAlpha(this.result, alpha)
        if (plain || plainUsed) transaction.setVisibility(this.plain, plain)
        plainUsed = plainUsed || plain
        transaction.apply()
    }

    fun fade(alpha: Float) = transaction.setAlpha(result, alpha).apply()

    fun close() {
        disconnect()
        if (plainUsed) transaction.reparent(plain, null)
        transaction.reparent(result, null).apply()
        output.release()
        result.release()
    }

    /** From Android 12 on, the system throws away touches on an app that is below a layer of another one, unless that is trusted. */
    private fun letTouchesThrough(layer: SurfaceControl) {
        if (Build.VERSION.SDK_INT < 31) return
        val simple = runCatching { hidden("setTrustedOverlay", SurfaceControl::class.java, Boolean::class.java) }.getOrNull()
        if (simple != null) simple.invoke(transaction, layer, true)
        else hidden("setTrustedOverlay", SurfaceControl::class.java, Int::class.java).invoke(transaction, layer, TRUSTED)
    }

    private fun container(name: String): SurfaceControl {
        val builder = SurfaceControl.Builder().setName(name)
        SurfaceControl.Builder::class.java.getDeclaredMethod("setContainerLayer").apply { isAccessible = true }.invoke(builder)
        return builder.build()
    }

    companion object {
        private const val TOP = Int.MAX_VALUE - 5
        private const val WINDOW_TYPE = 2
        private const val DONT_SCREENSHOT = 441731 // The mark for what only the real screen shows, up to Android 11
        // Three columns: what red, green and blue add to the result. The compositor calculates with linear light
        private val INVERT = floatArrayOf(.402f, -.598f, -.599f, -1.174f, -.174f, -1.175f, -.228f, -.228f, .772f).map { it * .85f }.toFloatArray()
        private val OFFSET = FloatArray(3) { .856f }

        private fun hidden(name: String, vararg types: Class<*>) =
            SurfaceControl.Transaction::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }

        private val setStack by lazy { hidden("setLayerStack", SurfaceControl::class.java, Int::class.java) }

        private val windowManager: Any by lazy {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "window")
            Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        }

        /** In pixels. */
        fun statusBar() = android.content.res.Resources.getSystem().run { getIdentifier("status_bar_height", "dimen", "android").let { if (it == 0) 0 else getDimensionPixelSize(it) } }

        /** Not when another app is next to it, as that one may have a dark mode of its own. */
        fun hasWholeScreen(pkg: String) = runCatching {
            val service = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
            val task = Class.forName("android.app.IActivityTaskManager").getMethod("getFocusedRootTaskInfo").invoke(service) as android.app.TaskInfo
            val config = android.content.res.Configuration::class.java.getField("windowConfiguration").get(android.app.TaskInfo::class.java.getMethod("getConfiguration").invoke(task))!!
            task.topActivity?.packageName == pkg && config.javaClass.getMethod("getWindowingMode").invoke(config) == 1 // Full screen
        }.onFailure { android.util.Log.w("Umbra", "task", it) }.getOrDefault(false)

        /** The size as it is turned now, and the density that the user has chosen. */
        data class Screen(val width: Int, val height: Int, val density: Float)

        private fun display(): Display {
            val displays = Class.forName("android.hardware.display.DisplayManagerGlobal").getMethod("getInstance").invoke(null)!!
            return displays.javaClass.getMethod("getRealDisplay", Int::class.java).invoke(displays, Display.DEFAULT_DISPLAY) as Display
        }

        fun screen(): Screen {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION") display().getRealMetrics(metrics)
            return Screen(metrics.widthPixels, metrics.heightPixels, metrics.density)
        }

        /**
         * Tries it out in a corner of a few pixels. Phones differ, and there are three ways to go wrong that would make the
         * screen unusable: no copy of the display arrives, the copy contains the result, which would then invert itself, or
         * the app below gets no touches.
         */
        fun test() {
            val screen = screen()
            val layers = Layers(TEST_SIZE, TEST_SIZE)
            val reader = ImageReader.newInstance(screen.width, screen.height, PixelFormat.RGBA_8888, 2)
            try {
                layers.output.lockCanvas(null).let { it.drawColor(TEST_COLOUR); layers.output.unlockCanvasAndPost(it) }
                layers.show(true)
                layers.connect(reader.surface, screen.width, screen.height)
                var seen = 0
                for (attempt in 1..30) {
                    Thread.sleep(50)
                    reader.acquireLatestImage()?.use { image ->
                        val plane = image.planes[0]
                        val pixel = plane.buffer.order(ByteOrder.LITTLE_ENDIAN).getInt((plane.rowStride + plane.pixelStride) * (TEST_SIZE / 2))
                        check(Pixels.distance(pixel, Integer.reverseBytes(TEST_COLOUR) ushr 8) > 8) { "The copy of the display contains the result" }
                        seen++
                    }
                    if (seen > 0 && attempt >= 6) break
                }
                check(seen > 0) { "No copy of the display arrives" }
                if (Build.VERSION.SDK_INT >= 31) {
                    val input = ProcessBuilder("dumpsys", "input").redirectErrorStream(true).start().inputStream.bufferedReader().use { it.readText() }
                    check(!blocksTouches(input, "Umbra#")) { "The app below would get no touches" }
                }
            } finally {
                layers.close()
                reader.close()
            }
        }

        private const val TRUSTED = 2
        private const val TEST_SIZE = 8
        private const val TEST_COLOUR = 0xFF47119C.toInt()
    }
}

/** Reads in what the system says about its [input] whether a layer is there that is not trusted. Not listed means not in the way. */
internal fun blocksTouches(input: String, layer: String) = input.lineSequence()
    .filter { "name=" in it && layer in it }
    .any { "TRUSTED_OVERLAY" !in it && "trustedOverlay=true" !in it }
