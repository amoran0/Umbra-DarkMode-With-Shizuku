package com.home.umbra

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.annotation.RequiresApi
import kotlin.math.abs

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
        val mend = Mend(screen.width, screen.height, screen.density, Layers.statusBar())
        val lens = Lens(screen.width, screen.height, layers.output, mend.cell)
        val tracker = Tracker(screen.width, screen.height, screen.density)
        var spots = emptyList<Mend.Spot>()
        var look = 0 // What the last frame looked like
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
            lens.keep(false)
            tracker.reset()
            rows = null
            spots = emptyList()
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
    private var started = false // The start screen is gone
    private var alone = false // The app has the whole screen, and may be copied
    private var aloneAt = 0L
    private var blackAsked = 0f
    private var askingAlone = false
    private var againIn = ALONE_MS
    private var restFor = 0L
    private val pace = Pace()
    private var hidden = false // Until the app stands still
    private var movingSince = 0L
    private var alpha = 1f
    private var alphaWanted = 1f
    private var frozen = false // The last frame fades away. What comes after it is not the app any more
    private var leaving = false // Nothing is left to do after that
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
        if (leaving) stop()
        if (target == pkg && start && onlyStart && started && !running) { restFor = 0; glance.run() } // Another page of it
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
        if (start) { plainNow = false; started = false; alone = false; aloneAt = 0; againIn = ALONE_MS; restFor = 0; endStartIn(NO_START_MS); return@post }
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
        if (onlyStart && running && !hidden && stage?.spots?.isNotEmpty() == true) { leaving = true; frozen = true; fadeTo(0f) } else stop()
        asker.post { reader?.close(); reader = null }
    }

    private fun fadeTo(wanted: Float) { alphaWanted = wanted; drawer.removeCallbacks(fade); drawer.post(fade) }

    /** Suddenly dark photos would look like a flicker. */
    private val fade: Runnable = object : Runnable {
        override fun run() {
            alpha = if (alpha < alphaWanted) minOf(alphaWanted, alpha + FADE_STEP) else maxOf(alphaWanted, alpha - FADE_STEP)
            if (frozen && alpha == 0f) {
                if (leaving) { stop(); return }
                frozen = false
                stage?.run { spots = emptyList(); drawn = false; layers.show(false) }
                drawer.postDelayed(askAgain, againIn)
                return
            }
            stage?.layers?.fade(alpha)
            if (alpha != alphaWanted) drawer.postDelayed(this, FADE_MS)
        }
    }

    private fun stop() {
        target = null
        hidden = false
        leaving = false
        frozen = false
        alpha = 1f
        peeking = null
        showing = false
        for (task in listOf(ask, look, judge, searchLast, endStart, glance, rest, settle, askAgain, fade)) drawer.removeCallbacks(task)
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
        if (!stage.lens.take()) return
        val pause = SystemClock.uptimeMillis() - frameAt
        frameAt += pause
        try { drawFrame(stage, pause) } finally { frameAt = SystemClock.uptimeMillis() }
    }

    /** @param pause for how long there was nothing to do */
    private fun drawFrame(stage: Stage, pause: Long) {
        val began = System.nanoTime()
        if (frozen) return
        if (onlyStart && started && peeking == null) {
            if (pace.slow && pause < SETTLE_MS && stage.spots.isNotEmpty()) waitUntilStill(stage) else { movingSince = 0; mend(stage, began, new = true, keep = pause > PAUSE_MS) }
            return
        }
        val rows = stage.lens.next()
        if (stage.lens.isSame(rows.pixels)) return
        stage.rows = rows
        peeking?.let { seen -> stop(); seen(rows, stage.screen.density); return }
        if (onlyStart) { coverStart(stage, rows); if (!plainNow) mend(stage, began); return }
        if (!showing) return
        stage.tracker.step(rows, stage.lens::columns)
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
        draw(stage)
        stage.lens.keep(pause > PAUSE_MS && !stage.opening, rows.pixels)
        stage.drawn = true
    }

    /** Only as long as the whole screen is plain and light, so nothing of the app itself is changed. */
    private fun coverStart(stage: Stage, rows: Rows) {
        val plain = rows.plainColour()?.takeIf { Pixels.light(it) > .25f }
        if (plain != null) {
            if (Pixels.light(plain) > .85f) stage.lens.show(stage.whole, stage.whole, emptyList(), null, 0f) else stage.lens.showOpening(plain)
        }
        if ((plain != null) == plainNow) return
        plainNow = plain != null
        stage.layers.show(plainNow || stage.spots.isNotEmpty())
        endStartIn(if (plainNow) LONGEST_START_MS else PAGE_MS)
    }

    private fun endStartIn(time: Long) { drawer.removeCallbacks(endStart); drawer.postDelayed(endStart, time) }

    /** The page is there. */
    private val endStart = Runnable {
        if (frozen) return@Runnable
        started = true
        plainNow = false
        stage?.let { it.layers.show(it.spots.isNotEmpty()) }
        restIn(MEND_FOR_MS)
    }

    /** The system darkens the app. This only brings back the photos and icons that it has made too dark to be seen. */
    private fun mend(stage: Stage, began: Long, new: Boolean = false, keep: Boolean = false) {
        val cells = stage.lens.coarseCells()
        if (new && stage.lens.isSame(cells.colours)) return
        stage.lens.keep(keep, cells.colours)
        val before = stage.spots
        var spots = stage.mend.find(cells, before)
        drawer.removeCallbacks(askAgain)
        if (spots.isNotEmpty()) {
            // Asking takes the system some time that the app needs while it scrolls. So it is rare, unless this looks like something else
            val other = before.isNotEmpty() && spots.none { s -> before.any { !it.box.and(s.box).isEmpty } }
            if (!askingAlone && SystemClock.uptimeMillis() - aloneAt >= (if (alone && !other) CHECK_MS else ALONE_MS)) askAlone(stage)
            if (!alone) drawer.postDelayed(askAgain, againIn) // It may be on its way there, and then stand still
        }
        if (!alone) spots = emptyList()
        stage.spots = spots
        if (spots.isEmpty()) stage.look = cells.colours.contentHashCode()
        if (spots.isNotEmpty()) stage.lens.showMended(spots, 14 * stage.screen.density)
        if (spots.isEmpty() != before.isEmpty() || hidden) {
            val soft = spots.isNotEmpty() && !plainNow && (hidden || !stage.drawn) // Not while scrolling, as they would come in late
            hidden = false
            if (spots.isNotEmpty()) stage.drawn = true
            alpha = if (soft) 0f else 1f
            stage.layers.show(plainNow || spots.isNotEmpty(), alpha = alpha)
            if (soft) fadeTo(1f) else drawer.removeCallbacks(fade)
        }
        if (spots.isNotEmpty()) pace.add((System.nanoTime() - began) / 1e6f)
        if (spots.isNotEmpty() && started) { restFor = 0; drawer.removeCallbacks(rest) } else if (started && !drawer.hasCallbacks(rest)) restIn(MEND_FOR_MS)
    }

    /**
     * Where the phone cannot keep up, scrolling comes first: the app is seen as it is while it moves, and what is hidden in it
     * comes back as soon as it stands still. Something that never stands still, such as a video, is drawn after a while.
     */
    private fun waitUntilStill(stage: Stage) {
        if (movingSince == 0L) movingSince = frameAt
        drawer.removeCallbacks(settle)
        if (frameAt - movingSince > LONGEST_MOVE_MS) { mend(stage, System.nanoTime()); return }
        if (!hidden) { hidden = true; stage.layers.show(false); stage.lens.keep(false) }
        drawer.postDelayed(settle, SETTLE_MS)
    }

    /** Whether what is on the screen is still the app, and all of it. Otherwise something would be made light on the home screen. */
    private fun askAlone(stage: Stage) {
        val pkg = target ?: return
        aloneAt = SystemClock.uptimeMillis()
        askingAlone = true
        // This part takes long. A window that may not be copied is black in the copy, so there is something to see if it has changed
        val all = !alone || abs(stage.mend.black - blackAsked) > .03f
        if (all) blackAsked = stage.mend.black
        asker.post {
            val turned = Layers.screen() != stage.screen
            val yes = !turned && Layers.hasWholeScreen(pkg) && !(all && isSecure(pkg))
            post {
                askingAlone = false
                if (target != pkg || !running || frozen || this.stage !== stage) return@post
                if (turned) { open(); return@post }
                if (alone == yes) return@post
                alone = yes
                againIn = ALONE_MS
                if (yes) mend(stage, System.nanoTime()) else if (stage.spots.isNotEmpty()) { frozen = true; fadeTo(0f) }
            }
        }
    }

    private val askAgain = Runnable {
        if (!running || frozen || target == null || alone) return@Runnable
        againIn = minOf(againIn * 2, LONGEST_ALONE_MS)
        stage?.let { mend(it, System.nanoTime()) }
    }

    private val settle = Runnable { stage?.let { if (running && hidden && !frozen) { movingSince = 0; mend(it, System.nanoTime(), keep = true) } } }

    /** Whether drawing takes too long for 60 frames in a second. */
    private class Pace {
        private var usual = 0f
        private var frames = 0
        var slow = false
            private set

        fun add(ms: Float) {
            usual = if (frames == 0) ms else usual * .95f + ms * .05f
            if (++frames < 60 || slow || usual < LONGEST_DRAW_MS) return
            slow = true
        }
    }

    private fun restIn(time: Long) { drawer.removeCallbacks(rest); drawer.postDelayed(rest, time) }

    /** Most apps have nothing to bring back. Frames cost power, so there is only a short look from time to time, and less often while nothing changes. */
    private val rest: Runnable = object : Runnable {
        private var last = 0
        override fun run() {
            val stage = stage ?: return
            if (stage.spots.isNotEmpty() || !running) return
            stage.pause()
            running = false
            restFor = if (stage.look == last) (restFor * 2).coerceIn(GLANCE_MS, LONGEST_REST_MS) else GLANCE_MS
            last = stage.look
            drawer.removeCallbacks(glance)
            drawer.postDelayed(glance, restFor)
        }
    }

    private val glance: Runnable = object : Runnable {
        override fun run() {
            drawer.removeCallbacks(this)
            if (target == null || running) return
            runCatching(::open).onFailure { Log.w(TAG, "glance", it) }
            restIn(GLANCE_FOR_MS)
        }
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
        private const val MEND_FOR_MS = 5000L
        private const val GLANCE_MS = 1500L
        private const val GLANCE_FOR_MS = 400L
        private const val LONGEST_REST_MS = 24_000L
        private const val ALONE_MS = 100L
        private const val LONGEST_ALONE_MS = 3200L
        private const val CHECK_MS = 1000L
        private const val SETTLE_MS = 90L
        private const val FADE_MS = 16L
        private const val FADE_STEP = .125f
        private const val PAUSE_MS = 40L
        private const val LONGEST_DRAW_MS = 15f
        private const val LONGEST_MOVE_MS = 3000L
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
