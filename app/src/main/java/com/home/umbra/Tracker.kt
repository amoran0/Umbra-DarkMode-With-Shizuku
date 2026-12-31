package com.home.umbra

/** Keeps track of where the photos are from one frame to the next. Following them is quick, and looking for new ones is not. */
class Tracker(private val width: Int, private val height: Int, private val density: Float) {
    private val minSize = (MIN_PHOTO_DP * density).toInt()
    private val whole = Box(0, 0, width, height)

    /**
     * Something that keeps its colours.
     * @property around the colour next to it, which is cut off
     * @property exact whether the edges come from the app itself, and not from the pixels
     * @property picture whether the app says that it is one
     */
    class Photo(val id: Int, val box: Box, val around: Int, val exact: Boolean, val picture: Boolean = false) {
        fun at(box: Box, exact: Boolean = this.exact) = Photo(id, box, around, exact, picture)
    }

    /** A place in the app that could be a photo. */
    class Spot(val box: Box, val picture: Boolean)

    /** What was on the screen when a search began. */
    class Search(val cells: Cells, val photos: List<Photo>, val area: Box, val page: Int, val movedX: Int, val movedY: Int)
    class Found(val search: Search, val gone: Set<Int>, val boxes: List<Pair<Box, Int>>)

    var photos: List<Photo> = emptyList()
        private set
    /** Where things scroll. Photos pass below what is outside. */
    var area = whole
        private set
    /** Another number after each change of the whole page. */
    var page = 0
        private set
    /** Whether the page has just changed as a whole. While it goes on changing, as in an animation, this is false again. */
    var newPage = false
        private set
    private var jumping = false
    private var areaKnown = false
    private var movedX = 0
    private var movedY = 0
    private var nextId = 0
    private var vertical = Motion(height)
    private var horizontal = Motion(width)

    /** For another app. */
    fun reset() {
        photos = emptyList()
        area = whole
        areaKnown = false
        page++
        started = false
        vertical = Motion(height)
        horizontal = Motion(width)
    }

    /** Whether anything is different from the frame before. */
    val changed get() = vertical.changed

    /** Follows the photos. [columns] gives [ROWS] samples of every column, of this frame or of the previous one. */
    fun step(rows: Rows, columns: (previous: Boolean) -> IntArray) {
        this.rows = rows
        val dy = vertical.step(rows.pixels, Rows.COLUMNS) { line, s -> line * Rows.COLUMNS + s }
        val top = vertical.changedFrom
        val bottom = vertical.changedTo
        val dx = if (!started || dy != 0 || bottom - top < minSize) { bandCount = 0; 0 } else sideways(top, bottom, columns)
        started = true
        val jump = dy == 0 && dx == 0 && vertical.changed > .4f
        newPage = jump && !jumping
        jumping = jump
        when {
            dy != 0 -> {
                if (!areaKnown) area = Box(0, vertical.movedFrom, width, vertical.movedTo)
                movedY += dy
                photos = photos.mapNotNull { moveDown(it, dy, rows) }
            }
            dx != 0 -> {
                movedX += dx
                val band = Box(0, top, width, bottom)
                photos = photos.mapNotNull { if (band.covers(it.box) && changed(it) > .3f) moveRight(it, dx) else it }
            }
            jump -> { // Another page, or a carousel that fades. Then there is more on the page, which stands still
                photos = photos.filter { changed(it) < .1f }
                area = whole
                areaKnown = false
                page++
            }
        }
    }

    /** How much is different where this photo is. The rest of the page does not matter. */
    private fun changed(photo: Photo) = vertical.changedIn(photo.box.top, photo.box.bottom, photo.box.left < width / 2, photo.box.right > width / 2)

    private var started = false
    private var rows: Rows? = null
    private var bandFrom = 0
    private var bandCount = 0
    private var bandPart = 0

    /**
     * A carousel is only a part of the height, so the samples outside of what has changed are left out. If the header
     * changes its colour at the same time, one half still has nothing but what moves.
     */
    private fun sideways(top: Int, bottom: Int, columns: (Boolean) -> IntArray): Int {
        val now by lazy(LazyThreadSafetyMode.NONE) { columns(false) }
        val before by lazy(LazyThreadSafetyMode.NONE) { columns(true) }
        val middle = (top + bottom) / 2
        for (i in 0..2) {
            val part = (bandPart + i) % 3 // What worked last comes first
            val dx = shift(if (part == 1) middle else top, if (part == 2) middle else bottom, { now }, { before })
            if (dx != 0) { bandPart = part; return dx }
        }
        return 0
    }

    private fun shift(top: Int, bottom: Int, now: () -> IntArray, before: () -> IntArray): Int {
        val from = (top * ROWS + height - 1) / height
        val count = (bottom * ROWS / height - from) and 1.inv()
        if (count < 2) return 0
        fun step(pixels: IntArray) = horizontal.step(pixels, count) { line, s -> (from + s) * width + line }
        if (from != bandFrom || count != bandCount) step(before())
        bandFrom = from
        bandCount = count
        return step(now())
    }

    fun search(cells: Cells) = Search(cells, photos, area, page, movedX, movedY)

    /** Looks for photos. This may take longer than a frame, and may be on another thread. */
    fun find(search: Search): Found {
        val cells = search.cells
        val gone = search.photos.filter { photo ->
            // Without the rim that was added below, or what has just been found could be refused here
            val samples = cells.samples((if (photo.exact) photo.box else shrink(photo.box)).and(whole))
            samples.size >= 20 && !(if (photo.picture) Pixels.isPicture(samples) else Pixels.isPhoto(samples)) && cells.darkness(photo.box) < .5f
        }.mapTo(HashSet()) { it.id }
        val kept = search.photos.filter { it.id !in gone }
        val found = Pixels.findPhotos(cells, minSize, search.area).map(::grow)
        val panels = Pixels.findDarkPanels(cells, (MIN_PANEL_DP * density).toInt()).filter { panel -> found.none { it.covers(panel) } }
        val fresh = found + panels
        return Found(search, gone, fresh.filter { box -> kept.none { it.box.covers(box) } }.map { it to around(it, cells) })
    }

    /** Takes over what was found, moved by as much as the screen has scrolled since. */
    fun add(found: Found) {
        if (found.search.page != page) return
        val dx = movedX - found.search.movedX
        val dy = movedY - found.search.movedY
        val fresh = found.boxes.mapNotNull { (box, around) ->
            val photo = Photo(nextId++, box.moved(dx, 0), around, false)
            if (dy == 0 || rows == null) photo else moveDown(photo, dy, rows!!)
        }
        photos = photos.filter { old -> old.id !in found.gone && (old.exact || fresh.none { it.box.covers(old.box) }) } +
            fresh.filter { new -> photos.none { it.exact && it.box.covers(new.box) } }
    }

    /** What the app says, for a screen that has stood still meanwhile. */
    fun correct(spots: List<Spot>, scrolling: Box?, cells: Cells, rows: Rows) {
        area = scrolling ?: whole
        areaKnown = scrolling != null
        val exact = ArrayList<Photo>()
        // Buttons on top of a photo show the photo behind them, but they are not photos
        spots.sortedByDescending { it.box.area }.forEach { spot ->
            val samples = cells.samples(spot.box)
            val large = spot.box.width >= minSize * 2 && spot.box.height >= minSize * 2
            val picture = large && (spot.picture && Pixels.isPicture(samples) || rows.isCode(spot.box))
            if ((picture || Pixels.isPhoto(samples)) && exact.none { it.box.covers(spot.box) }) exact += Photo(nextId++, spot.box, around(spot.box, cells), true, picture)
        }
        photos = exact + photos.filter { old -> !old.exact && exact.none { it.box.covers(old.box) || old.box.covers(it.box) } }
    }

    private fun moveDown(photo: Photo, dy: Int, rows: Rows): Photo? {
        val old = photo.box
        if (old.and(area).isEmpty) return photo // A bar that stands still
        var top = old.top + dy
        var bottom = old.bottom + dy
        // A photo that was cut off by the edge goes on until its surroundings appear
        if (dy < 0 && old.bottom >= area.bottom - 2) bottom = (bottom until area.bottom).firstOrNull { ends(it, 1, photo, rows) } ?: area.bottom
        if (dy > 0 && old.top <= area.top + 2) top = (top downTo area.top + 1).firstOrNull { ends(it - 1, -1, photo, rows) } ?: area.top
        val box = Box(old.left, top, old.right, bottom)
        return if (box.and(area).isEmpty) null else photo.at(box)
    }

    private fun ends(y: Int, step: Int, photo: Photo, rows: Rows) =
        (0..3).all { rows.rowIs(y + it * step, photo.box.left, photo.box.right, photo.around) }

    private fun moveRight(photo: Photo, dx: Int): Photo? {
        val old = photo.box
        val cutLeft = dx > 0 && old.left <= 2
        val cutRight = dx < 0 && old.right >= width - 2
        val box = Box(if (cutLeft) 0 else old.left + dx, old.top, if (cutRight) width else old.right + dx, old.bottom)
        return if (box.and(whole).isEmpty) null else photo.at(box, photo.exact && !cutLeft && !cutRight)
    }

    /** The colour that is the most common right next to it. */
    private fun around(box: Box, cells: Cells): Int {
        val c = cells.of(box)
        val counts = HashMap<Int, Int>()
        fun add(x: Int, y: Int) { if (x in 0 until cells.across && y in 0 until cells.down) counts.merge(cells.colours[y * cells.across + x] and Pixels.RGB, 1, Int::plus) }
        for (x in c.left until c.right) { add(x, c.top - 2); add(x, c.bottom + 1) }
        for (y in c.top until c.bottom) { add(c.left - 2, y); add(c.right + 1, y) }
        return counts.maxByOrNull { it.value }?.key ?: Pixels.RGB
    }

    private fun Cells.darkness(box: Box) = samples(box).let { s -> if (s.isEmpty()) 0f else s.count { Pixels.light(it) < .35f }.toFloat() / s.size }

    /** The drawing cuts off what has the colour of the surroundings, so too large is better than too small. */
    private fun grow(box: Box) = Box(box.left - Cells.CELL, box.top - Cells.CELL, box.right + Cells.CELL, box.bottom + Cells.CELL).and(whole)

    private fun shrink(box: Box) = Box(box.left + Cells.CELL, box.top + Cells.CELL, box.right - Cells.CELL, box.bottom - Cells.CELL)

    companion object {
        const val ROWS = 64
        const val MIN_PHOTO_DP = 40
        const val MIN_PANEL_DP = 56
    }
}
