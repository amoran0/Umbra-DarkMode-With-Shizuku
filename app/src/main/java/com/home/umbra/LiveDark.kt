package com.home.umbra

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.annotation.RequiresApi

/** Darkens the app in front by drawing it again. */
interface Redraw {
    fun show(pkg: String, layer: Layer)
    /** One look at what is on the screen, if nothing is being drawn. */
    fun peek(seen: (rows: Rows, density: Float) -> Unit)
    fun hide()
    fun close()
}

/**
 * Darkens an app that refuses it, and leaves its photos as they are. Each frame of the screen is drawn again, so whatever
 * moves in it stays together. While nothing changes there are no frames and this does nothing.
 *
 * At 120 Hz there are 8 ms for a frame. So each one only gets what it cannot do without, which is following what moves,
 * and photos are looked for on another thread.
 */
@RequiresApi(29)
class LiveDark private constructor(private val isSecure: (String) -> Boolean, private val onLearned: (pkg: String, light: Boolean) -> Unit, private val onBroken: (String?) -> Unit) : Redraw {
    private val drawing = HandlerThread("umbra-draw", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val drawer = Handler(drawing.looper)
    private val finding = HandlerThread("umbra-find").apply { start() }
    private val finder = Handler(finding.looper)
    private val asking = HandlerThread("umbra-ask").apply { start() }
    private val asker = Handler(asking.looper)

    /** Everything that depends on the size of the screen. */
    private inner class Stage(val screen: Layers.Companion.Screen) {
        val whole = Box(0, 0, screen.width, screen.height)
        val layers = Layers(screen.width, screen.height)
        val lens = Lens(screen.width, screen.height, layers.output)
        val tracker = Tracker(screen.width, screen.height, screen.density)
        var rows: Rows? = null
        var keyboard: Box? = null
        var bounds: Box? = null // Of the app, if it does not have the whole screen
        var opening = true // The app has not drawn its first page yet
        var dark = false
        var black = false
        var secure = false
        var drawn = false
        var searching = false
        var searchAgain = false // Something has changed since the last one began
        var searchedAt = 0L

        init {
            lens.input.setOnFrameAvailableListener({ if (stage === this) runCatching { if (running) onFrame(this) else lens.drain() }.onFailure { Log.w(TAG, "frame", it) } }, drawer)
        }

        private val input = Surface(lens.input)

        /** Starts with an app. The stage is kept from one to the next, as building it takes too long to be unseen. */
        fun open() {
            lens.drain()
            tracker.reset()
            rows = null
            keyboard = null
            bounds = null
            dark = false
            black = false
            secure = false
            opening = true
            drawn = false
            searchAgain = false
            layers.connect(input)
        }

        fun pause() { layers.show(false); layers.disconnect() }
        fun close() { layers.close(); lens.close() }
    }

    // Only touched on the drawing thread
    private var target: String? = null
    private var showing = false // Otherwise the app is only being looked at
    private var since = 0L
    private var chosen = false
    private var onlyStart = false
    private var peeking: ((Rows, Float) -> Unit)? = null
    private var plainNow = false
    private var plainSeen = false
    private var darkPages = 0
    private var judged = false // Whether the app has a dark mode of its own is known
    private var stage: Stage? = null
    private var running = false // The stage gets frames
    private var inFront = true
    private var version = 0 // Of what is on the screen, to notice that an answer is too late
    private var askedAt = 0L
    private var frameAt = 0L
    private var failures = 0

    // Only touched on the asking thread
    private var reader: ScreenReader? = null

    override fun show(pkg: String, layer: Layer) = post {
        chosen = layer == Layer.CHOSEN
        val onlyLook = layer == Layer.WATCH
        val start = layer == Layer.START
        if (target == pkg && (showing || onlyLook || start)) return@post
        if (target != pkg) {
            stop()
            target = pkg
            inFront = true
            since = SystemClock.uptimeMillis()
            judged = false
            darkPages = 0
            onlyStart = start
            open()
        }
        if (start) { plainNow = false; plainSeen = false; endStartIn(NO_START_MS); return@post }
        if (onlyLook) drawer.postDelayed(look, LOOK_MS) else begin()
    }

    private fun open() {
        val screen = Layers.screen()
        if (stage?.screen != screen) { stage?.close(); stage = null }
        val ready = stage ?: Stage(screen).also { stage = it }
        ready.open()
        running = true
    }

    private fun begin() {
        showing = true
        if (!judged && !chosen) drawer.postDelayed(judge, JUDGE_MS)
        stage?.let { stage -> if (stage.rows != null) { version++; search(stage); drawer.post(ask) } }
        asker.post { runCatching { if (reader == null) reader = ScreenReader(asking.looper, ::checkFront, ::checkFrames) }.onFailure { Log.w(TAG, "reader", it) } }
    }

    override fun peek(seen: (Rows, Float) -> Unit) = post {
        if (running) return@post
        peeking = seen
        open()
    }

    override fun hide() = post {
        stop()
        asker.post { reader?.close(); reader = null }
    }

    private fun stop() {
        target = null
        peeking = null
        showing = false
        for (task in listOf(ask, look, judge, searchLast, endStart)) drawer.removeCallbacks(task)
        if (running) stage?.pause()
        running = false
    }

    override fun close() {
        hide()
        post { stage?.close(); stage = null }
        drawer.post { asking.quitSafely(); finding.quitSafely(); drawing.quitSafely() }
        drawing.join(2000)
    }

    private fun post(block: () -> Unit) { drawer.post { runCatching(block).onFailure { Log.w(TAG, "failed", it) } } }

    /**
     * The app is new in front. If it is still light after a moment, the system's dark mode did not work.
     * Frames cost power, so after the first seconds there is only a short look from time to time.
     */
    private val look = object : Runnable {
        private var light = 0
        override fun run() {
            val pkg = target ?: return
            if (showing) return
            val now = SystemClock.uptimeMillis()
            if (!running) { // Time for another look
                runCatching(::open).onFailure { Log.w(TAG, "look", it) }
                drawer.postDelayed(this, LOOK_MS)
                return
            }
            val stage = stage ?: return
            val rows = stage.rows
            val starting = rows?.plainColour() != null // A start screen says nothing
            light = if (rows != null && !starting && rows.darkness(stage.whole) < .4f) light + 1 else 0
            when {
                light >= 2 -> { light = 0; judged = true; onLearned(pkg, true); begin() }
                light == 1 || now - since < LOOK_FOR_MS -> drawer.postDelayed(this, LOOK_MS)
                else -> {
                    stage.pause()
                    running = false
                    if (now - since < LOOK_AGAIN_FOR_MS) drawer.postDelayed(this, LOOK_AGAIN_MS)
                }
            }
        }
    }

    /**
     * An app whose page is dark without any help has a dark mode of its own, and is none of our business. It has to be so
     * twice, and never light in between, as a light app can have a dark photo in front as well.
     */
    private val judge = object : Runnable {
        override fun run() {
            val pkg = target ?: return
            val rows = stage?.rows
            if (judged || chosen || !showing || SystemClock.uptimeMillis() - since > JUDGE_FOR_MS) return
            when {
                rows == null || !inFront || rows.plainColour() != null -> Unit // A start screen says nothing
                rows.isDarkPage() -> if (++darkPages >= 2) { judged = true; onLearned(pkg, false); stop(); return }
                rows.darkness(stage!!.whole) < .4f -> { judged = true; return }
            }
            drawer.postDelayed(this, JUDGE_MS)
        }
    }

    private fun onFrame(stage: Stage) {
        val started = System.nanoTime()
        val rows = stage.lens.next() ?: return
        frameAt = SystemClock.uptimeMillis()
        stage.rows = rows
        peeking?.let { seen -> stop(); seen(rows, stage.screen.density); return }
        if (onlyStart) { coverStart(stage, rows); return }
        if (!showing) return
        val read = System.nanoTime()
        stage.tracker.step(rows, stage.lens::columns)
        val followed = System.nanoTime()
        val changed = stage.tracker.changed > 0
        if (changed) {
            version++
            if (stage.tracker.newPage) stage.tracker.run { add(find(search(stage.lens.cells()))) } // Nothing moves, so there is time
            else if (stage.searching || frameAt - stage.searchedAt < SEARCH_MS) stage.searchAgain = true else search(stage)
            drawer.removeCallbacks(searchLast)
            if (stage.searchAgain) drawer.postDelayed(searchLast, SEARCH_MS)
            drawer.removeCallbacks(ask)
            drawer.postDelayed(ask, if (frameAt - askedAt > 1500) 0 else QUIET_MS)
        }
        val first = !stage.drawn
        draw(stage)
        stage.drawn = true
        if (first) Log.i(TAG, "$target is covered after ${SystemClock.uptimeMillis() - since} ms")
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            val done = System.nanoTime()
            Log.d(TAG, "frame ${(done - started) / 100_000 / 10f} ms: read ${(read - started) / 100_000 / 10f}, follow ${(followed - read) / 100_000 / 10f}, draw ${(done - followed) / 100_000 / 10f}, photos ${stage.tracker.photos.size}")
        }
    }

    /** Only as long as the whole screen is plain and light, so nothing of the app itself is changed. */
    private fun coverStart(stage: Stage, rows: Rows) {
        val plain = rows.plainColour()?.takeIf { Pixels.light(it) > .25f }
        if (plain != null) {
            if (Pixels.light(plain) > .85f) stage.lens.show(stage.whole, stage.whole, emptyList(), null, 0f) else stage.lens.showOpening(plain)
        }
        if ((plain != null) == plainNow) return
        plainNow = plain != null
        stage.layers.show(plainNow)
        if (plainNow && !plainSeen) { plainSeen = true; Log.i(TAG, "The start screen of $target is covered after ${SystemClock.uptimeMillis() - since} ms") }
        endStartIn(if (plainNow) LONGEST_START_MS else PAGE_MS)
    }

    private fun endStartIn(time: Long) { drawer.removeCallbacks(endStart); drawer.postDelayed(endStart, time) }

    /** The page is there. The target stays, as this is not needed again until another app has been in front. */
    private val endStart = Runnable {
        if (running) stage?.pause()
        running = false
        Log.i(TAG, "$target has started after ${SystemClock.uptimeMillis() - since} ms")
    }

    /** For the last frames of a movement. */
    private val searchLast = Runnable { stage?.let { if (it.searchAgain && !it.searching && showing) runCatching { search(it) } } }

    private fun search(stage: Stage) {
        stage.searching = true
        stage.searchAgain = false
        stage.searchedAt = SystemClock.uptimeMillis()
        val search = stage.tracker.search(stage.lens.cells())
        finder.post {
            val found = runCatching { stage.tracker.find(search) }.onFailure { Log.w(TAG, "find", it) }.getOrNull()
            post {
                stage.searching = false
                if (this.stage !== stage || found == null) return@post
                val before = stage.tracker.photos
                stage.tracker.add(found)
                if (before != stage.tracker.photos) draw(stage)
            }
        }
    }

    private fun draw(stage: Stage) {
        val rows = stage.rows ?: return
        val whole = stage.whole
        val density = stage.screen.density
        val black = rows.darkness(whole) == 1f && rows.rowIs(whole.bottom / 3, 0, whole.right, 0) && rows.rowIs(whole.bottom / 2, 0, whole.right, 0) && rows.rowIs(whole.bottom * 2 / 3, 0, whole.right, 0)
        if (black != stage.black) { // A window that may not be copied is black here
            stage.black = black
            stage.secure = black && target?.let(isSecure) == true
        }
        if (stage.opening) {
            val plain = rows.plainColour()
            val coloured = plain != null && Pixels.light(plain) in .25f..(.85f) // White is darkened like any page
            if (coloured || plain == null && rows.lightness() < .5f && SystemClock.uptimeMillis() - since < OPENING_MS) {
                stage.lens.showOpening(plain.takeIf { coloured })
                stage.layers.show(inFront)
                return
            }
            stage.opening = false
        }
        val share = rows.darkness(stage.bounds ?: whole)
        stage.dark = if (stage.dark) share > .42f else share > .55f
        val bar = (MAX_BAR_DP * density).toInt()
        val body = when {
            stage.dark -> Box(0, 0, 0, 0)
            stage.bounds != null -> stage.bounds!!
            else -> Box(0, rows.darkEdge(true, bar), whole.right, whole.bottom - rows.darkEdge(false, bar))
        }
        stage.lens.show(body, stage.tracker.area, stage.tracker.photos, stage.keyboard, CORNER_DP * density)
        stage.layers.show(inFront && !stage.secure, inFront && stage.secure)
    }

    /** Once things stand still the app is asked, which is more exact than the pixels. */
    private val ask = Runnable {
        val stage = stage ?: return@Runnable
        val asked = version
        askedAt = SystemClock.uptimeMillis()
        asker.post {
            val reader = reader ?: return@post
            val screen = runCatching { reader.read((Tracker.MIN_PHOTO_DP * stage.screen.density).toInt()) }.getOrNull() ?: return@post
            post {
                val rows = stage.rows
                if (this.stage !== stage || version != asked || rows == null || !showing) return@post
                val spots = screen.spots.map { Tracker.Spot(it.box.and(stage.whole), it.picture) }.filter { it.box.area < stage.whole.area * .9 }
                stage.tracker.correct(spots, screen.scrolling?.and(stage.whole), stage.lens.cells(), rows)
                stage.keyboard = screen.keyboard
                draw(stage)
                if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "asked: ${SystemClock.uptimeMillis() - askedAt} ms, spots ${spots.size}, photos ${stage.tracker.photos.size}, area ${stage.tracker.area}")
            }
        }
    }

    /** The notifications, the lock screen, a turned screen and a divided one do not go through the activity manager. */
    private fun checkFront() {
        val reader = reader ?: return
        val front = reader.front() ?: return
        val bounds = runCatching { reader.bounds(front) }.getOrNull()
        post {
            val pkg = target ?: return@post
            // An app that is opening does not have the focus yet, so only the system's own windows count
            inFront = front != SYSTEM_WINDOWS
            val old = stage ?: return@post
            if (Layers.screen() != old.screen) open() else {
                if (front == pkg) old.bounds = bounds?.and(old.whole)?.takeIf { it.area < old.whole.area * .85 }
                old.layers.show(inFront && !old.secure && old.rows != null, inFront && old.secure)
            }
        }
    }

    /** The app has scrolled, so there must be a frame. A phone where this stops working would seem to hang. */
    private fun checkFrames() {
        val scrolled = SystemClock.uptimeMillis()
        if (scrolled - checkedAt < 1000) return
        checkedAt = scrolled
        drawer.postDelayed({
            val old = stage
            if (old == null || !showing || !inFront || old.secure || frameAt > scrolled - 300) { if (old != null) failures = 0; return@postDelayed }
            Log.w(TAG, "No frames")
            if (++failures < 3) runCatching { old.pause(); open() } else onBroken(target)
        }, 500)
    }
    private var checkedAt = 0L

    companion object {
        private const val TAG = "UmbraLive"
        private const val CORNER_DP = 24
        private const val MAX_BAR_DP = 56
        private const val QUIET_MS = 120L
        private const val SYSTEM_WINDOWS = "com.android.systemui" // The notifications and the lock screen
        private const val OPENING_MS = 1200L
        private const val NO_START_MS = 4000L // Then it has none
        private const val PAGE_MS = 400L
        private const val LONGEST_START_MS = 20_000L
        private const val JUDGE_MS = 1500L
        private const val JUDGE_FOR_MS = 20_000L
        private const val SEARCH_MS = 32L
        private const val LOOK_MS = 350L
        private const val LOOK_FOR_MS = 5000L
        private const val LOOK_AGAIN_MS = 3000L
        private const val LOOK_AGAIN_FOR_MS = 120_000L

        /** Fails where the phone does not allow this. */
        fun start(isSecure: (String) -> Boolean, onLearned: (String, Boolean) -> Unit, onBroken: (String?) -> Unit): Redraw {
            Layers.test()
            return LiveDark(isSecure, onLearned, onBroken).apply { post { stage = Stage(Layers.screen()) } }
        }
    }
}
