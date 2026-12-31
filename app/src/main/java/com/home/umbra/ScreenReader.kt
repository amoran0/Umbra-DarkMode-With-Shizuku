package com.home.umbra

import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Build
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** Asks the open app where things are, through the connection that Android's own test tools use. */
class ScreenReader(looper: Looper, onWindows: () -> Unit, onScroll: () -> Unit) {
    /**
     * @property spots places that could be photos: the pixels have to decide
     * @property scrolling the largest part that scrolls
     */
    class Screen(val spots: List<Tracker.Spot>, val scrolling: Box?, val keyboard: Box?)

    private val automation: UiAutomation
    private val link = Class.forName("android.app.UiAutomationConnection").getConstructor().newInstance()

    init {
        val type = Class.forName("android.app.IUiAutomationConnection")
        // The first parameters have changed over time: (Looper, link), then (display, Looper, link)
        val constructor = UiAutomation::class.java.declaredConstructors.first { c ->
            c.parameterTypes.last() == type && c.parameterTypes.all { it == type || it == Looper::class.java || it == Int::class.java }
        }
        constructor.isAccessible = true
        automation = constructor.newInstance(*constructor.parameterTypes.map { if (it == type) link else if (it == Looper::class.java) looper else 0 }.toTypedArray()) as UiAutomation
        UiAutomation::class.java.getDeclaredMethod("connect", Int::class.java).apply { isAccessible = true }
            .invoke(automation, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        automation.serviceInfo = automation.serviceInfo.apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            notificationTimeout = 0
        }
        automation.setOnAccessibilityEventListener { if (it.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) onScroll() else onWindows() }
    }

    /** The app that has the focus: the lock screen and the notifications are the system's. */
    fun front(): String? = automation.rootInActiveWindow?.packageName?.toString()

    /** Where the app is, which is a part of the screen when two are open side by side. */
    fun bounds(pkg: String): Box? = automation.windows
        .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName == pkg }
        .map { window -> Rect().also(window::getBoundsInScreen).box() }.maxByOrNull { it.area }

    /** Takes the open app some time, so it should not be busy. */
    fun read(minSize: Int): Screen {
        clearCache() // It does not notice that things have moved
        val spots = ArrayList<Tracker.Spot>()
        val scrolling = ArrayList<Box>()
        automation.rootInActiveWindow?.let { collect(it, minSize, spots, scrolling) }
        val keyboard = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?.let { window -> Rect().also(window::getBoundsInScreen).box() }?.takeUnless(Box::isEmpty)
        return Screen(spots, scrolling.maxByOrNull { it.area }, keyboard)
    }

    private fun Rect.box() = Box(left, top, right, bottom)

    private fun collect(node: AccessibilityNodeInfo, minSize: Int, spots: MutableList<Tracker.Spot>, scrolling: MutableList<Box>) {
        if (!node.isVisibleToUser) return
        val box = Rect().also(node::getBoundsInScreen).box()
        if (box.width < minSize || box.height < minSize) return // Nothing inside can be large enough either
        if (node.isScrollable && box.height > minSize * 4) scrolling += box
        if (node.text.isNullOrEmpty() && !node.isScrollable) {
            val named = node.className?.let { PICTURES.any(it::endsWith) } == true
            val described = node.childCount < 3 && node.contentDescription?.contains(PICTURE) == true // Compose only has a description
            if (named || described || node.childCount == 0) spots += Tracker.Spot(box, named || described)
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, minSize, spots, scrolling) }
    }

    private fun clearCache() {
        if (Build.VERSION.SDK_INT >= 34) automation.clearCache() else clear?.let { runCatching { it.second.invoke(it.first) } }
    }

    private val clear by lazy {
        runCatching {
            val client = Class.forName("android.view.accessibility.AccessibilityInteractionClient")
            client.getMethod("getInstance").invoke(null) to client.getMethod("clearCache")
        }.getOrNull()
    }

    @SuppressLint("SoonBlockedPrivateApi", "PrivateApi") // As in Layers
    fun close() {
        automation.setOnAccessibilityEventListener(null)
        // Closing puts the rotation lock back to what it was at the start, but someone may have changed it since
        runCatching {
            link.javaClass.getDeclaredField("mInitialFrozenRotation").apply { isAccessible = true }.setInt(link, -1)
            link.javaClass.getDeclaredMethod("storeRotationStateLocked").apply { isAccessible = true }.invoke(link)
        }.onFailure { Log.w("Umbra", "rotation", it) }
        runCatching { UiAutomation::class.java.getDeclaredMethod("disconnect").apply { isAccessible = true }.invoke(automation) }
    }

    private companion object {
        val PICTURES = listOf("ImageView", ".Image", "SurfaceView", "TextureView", "VideoView")
        val PICTURE = Regex("image|imagen|photo|foto|picture|bild", RegexOption.IGNORE_CASE)
    }
}
