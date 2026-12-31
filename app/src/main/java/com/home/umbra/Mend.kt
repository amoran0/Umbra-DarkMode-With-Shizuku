package com.home.umbra

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Finds what the system has made too dark to be seen. It darkens colours, but a photo that a page multiplies with its white
 * background then becomes nearly black on black, and so does a black icon that it takes for a picture. The shapes are still
 * there, in the lowest steps of brightness, so [Lens] can bring them back. Each frame is judged by itself, so nothing has to
 * be followed. All calls belong on one thread.
 */
class Mend(width: Int, height: Int, private val density: Float, bar: Int = 0) {
    /**
     * @property white the level, of 255, that was white
     * @property tile a photo with the white around it, and not an icon
     * @property page the level of the page around a tile that is lighter, or -1. The edge between the two is within [NEAR] pixels of that of [box]
     */
    data class Spot(val box: Box, val white: Int, val tile: Boolean, val page: Int = -1) {
        val raised get() = page >= 0
    }

    /** The side of a cell. Larger ones would lose the icons, and smaller ones take longer. */
    val cell = max(Cells.CELL, (4.25f * density).toInt())
    private val across = width / cell
    private val down = height / cell
    private val size = across * down
    private val top = (bar + cell - 1) / cell // The status bar is the system's
    private val level = IntArray(size) // The brightest channel
    private val uneven = IntArray(size)
    private val kind = ByteArray(size)
    private var seen = IntArray(0) // The colours
    /** How much of the last frame had no light at all, from 0 to 1. */
    var black = 0f
        private set
    private fun cellsOf(dp: Int) = max(1, (dp * density / cell).toInt())
    private val edge = cellsOf(9)
    private val few = max(1, 64 * 8 / (cell * cell)) // As many as are 8 of the smallest cells
    private val minPhoto = cellsOf(32)
    private val minIcon = cellsOf(10)
    private val maxIcon = cellsOf(48)
    private val flats = Areas()
    private val islands = Areas()
    private val shapes = Areas()
    private val tiles = ArrayList<Int>()
    private val alike = BooleanArray(LIMIT + 1)

    /** @param before what the last frame had, which is let go less easily */
    fun find(cells: Cells, before: List<Spot> = emptyList()): List<Spot> {
        if (!read(cells)) return emptyList()
        val spots = ArrayList<Spot>()
        val usual = findRaised(cells, before, spots)
        findIslands(cells, before, spots)
        findOthers(cells, before, spots, usual)
        return spots
    }

    /** Returns whether anything is dark at all. */
    private fun read(cells: Cells): Boolean {
        val colours = cells.colours
        seen = colours
        // Fields are read again for each cell, and these are not
        val level = level
        val uneven = uneven
        val kind = kind
        val from = top * across
        var dark = 0
        var none = 0
        for (i in 0 until size) {
            val c = colours[i]
            if (c == 0) none++
            val high = max(c and 255, max(c shr 8 and 255, c shr 16 and 255))
            val off = c ushr 24
            level[i] = high
            uneven[i] = off
            if (i < from || high > LIMIT || off > LIMIT) kind[i] = LIGHT else { kind[i] = if (off <= 1) FLAT else SHAPE; dark++ }
        }
        black = none.toFloat() / size
        return dark >= minIcon * minIcon
    }

    /** Tiles that are lighter than what is around them. Once one of a level has a photo, all of that level are alike. */
    private fun findRaised(cells: Cells, before: List<Spot>, spots: MutableList<Spot>): Int {
        flats.collect(FLAT, exact = true)
        tiles.clear()
        for (l in alike.indices) alike[l] = before.any { it.tile && abs(it.white - l) <= 1 }
        for (a in flats.found) {
            val white = flats.level(a)
            if (white < MIN_WHITE || flats.count[a] < minPhoto) continue
            val b = flats.box(a)
            if (b.width >= across - 2) continue // The page itself
            if (max(b.width, b.height) < minPhoto || min(b.width, b.height) < 2 || b.area > size * 6 / 10 || !raised(b, white) || !hasRim(b, white) || !hasCorners(b) || hidden(b) * 100 < b.area * 60) continue
            tiles += a
            if (min(b.width, b.height) >= minPhoto && hasPhoto(b, white, few) && !hasText(b)) for (l in white - 1..min(LIMIT, white + 1)) alike[l] = true
        }
        tiles.sortByDescending { flats.box(it).area }
        var usual = DEFAULT_WHITE
        for (a in tiles) {
            val white = flats.level(a)
            val b = flats.box(a)
            if (!alike[white] || spots.any { cells.of(it.box).covers(b) } || hasText(b)) continue
            if (spots.isEmpty()) usual = white
            val page = around(wider(b), 50)
            spots += if (page in 0..white - 4) Spot(edges(cells, b, page, white), white, tile = true, page) else Spot(grown(cells, b), white, tile = true)
        }
        return usual
    }

    /** A tile in a coloured card is an island of its own. The bars are black, and join what is above and below. */
    private fun findIslands(cells: Cells, before: List<Spot>, spots: MutableList<Spot>) {
        for (i in 0 until size) if (kind[i] == FLAT && level[i] <= BLACK) kind[i] = BAR
        islands.collect(FLAT, SHAPE)
        val more = before.any { it.tile && !it.raised }
        for (again in 0..1) for (a in islands.found) {
            val b = islands.box(a)
            if (max(b.width, b.height) in minIcon..maxIcon && again == 0) addIcon(cells, b, a, before, spots)
            // What is as wide as the screen is the page
            if (max(b.width, b.height) < minPhoto || min(b.width, b.height) < 3 || b.width >= across - 2 || b.area > size * 45 / 100) continue
            val box = grown(cells, b)
            // With such tiles in it, it is the page as well
            if (!hasCorners(b) || spots.any { cells.of(it.box).covers(b) || it.raised && box.covers(it.box) }) continue
            val known = before.any { it.tile && it.box.covers(box) }
            val full = hidden(b) * 100
            if (full < b.area * (if (known) 65 else 80)) continue
            val white = commonest(b)
            if (white < MIN_WHITE) continue
            val photo = min(b.width, b.height) >= minPhoto && hasPhoto(b, white, if (known) max(1, few / 2) else few + 1)
            // An empty one next to others with a photo belongs to them
            if (!photo && (again == 0 || full < b.area * 88 || !known && !more && spots.none { !it.raised && it.white == white })) continue
            if (!hasText(b)) spots += Spot(box, white, tile = true)
        }
    }

    /** One dark colour on black: most of the uneven cells have an edge from the one to the other. */
    private fun addIcon(cells: Cells, b: Box, a: Int, before: List<Spot>, spots: MutableList<Spot>) {
        val sharp = islands.most[a]
        if (sharp < 9 || min(b.width, b.height) < minIcon / 2 || around(b, 80) !in 0..BLACK || !onBar(b.top - 1) && !onBar(b.bottom)) return
        val box = grown(cells, b)
        val known = before.any { it.box.covers(box) }
        val edges = count(b) { uneven[it] * 10 >= sharp * 6 }
        val all = count(b) { uneven[it] > 1 }
        if (edges >= 4 && edges * 100 >= all * (if (known) 35 else 50)) spots += Spot(box, max(DEFAULT_WHITE, sharp), tile = false)
    }

    /** Buttons are on something black that is about as wide as the screen. Black in a photo is not. */
    private fun onBar(y: Int) = y in 0 until down && count(Box(0, y, across, y + 1)) { kind[it] == BAR } * 2 > across

    /** Photos without anything around them. */
    private fun findOthers(cells: Cells, before: List<Spot>, spots: MutableList<Spot>, usual: Int) {
        shapes.collect(SHAPE)
        for (a in shapes.found) {
            val b = shapes.box(a)
            if (min(b.width, b.height) < minPhoto || b.area > size * 45 / 100) continue
            val box = grown(cells, b)
            if (spots.any { it.box.covers(box) || it.tile && box.covers(it.box) } || !hasCorners(b)) continue
            val known = before.any { it.box.covers(box) }
            if (hidden(b) * 100 < b.area * (if (known) 75 else 88) || shapes.count[a] * 100 < b.area * (if (known) 20 else 30) || hasText(b)) continue
            val around = around(b, 55)
            if (around < 0) continue // A part of something larger
            spots += Spot(box, if (around < MIN_WHITE) usual else around, tile = true)
        }
    }

    /** Dark things in a normal photo are seldom rectangles. */
    private fun hasCorners(b: Box): Boolean {
        val x = max(1, b.width / 10)
        val y = max(1, b.height / 10)
        fun dark(x: Int, y: Int) = kind[y.coerceIn(b.top, b.bottom - 1) * across + x.coerceIn(b.left, b.right - 1)] != LIGHT
        return dark(b.left + x, b.top + y) && dark(b.right - 1 - x, b.top + y) && dark(b.left + x, b.bottom - 1 - y) && dark(b.right - 1 - x, b.bottom - 1 - y)
    }

    private inline fun count(b: Box, which: (Int) -> Boolean): Int {
        var n = 0
        for (y in b.top until b.bottom) for (i in y * across + b.left until y * across + b.right) if (which(i)) n++
        return n
    }

    private fun hidden(b: Box) = count(b) { kind[it] != LIGHT }

    /** Shapes that are not just the edges of something light. */
    private fun hasPhoto(b: Box, white: Int, least: Int): Boolean {
        var n = 0
        for (y in max(1, b.top) until min(down - 1, b.bottom)) for (i in y * across + max(1, b.left) until y * across + min(across - 1, b.right)) {
            if ((kind[i] == SHAPE && uneven[i] >= 3 || kind[i] != LIGHT && kind[i] != SHAPE && level[i] <= white - 4) &&
                kind[i - 1] != LIGHT && kind[i + 1] != LIGHT && kind[i - across] != LIGHT && kind[i + across] != LIGHT && ++n >= least) return true
        }
        return false
    }

    /** Whether the white goes around what is in [b]. In a dark photo the brightness changes little by little. */
    private fun hasRim(b: Box, white: Int): Boolean {
        var all = 0
        var same = 0
        around(Box(b.left + 1, b.top + 1, b.right - 1, b.bottom - 1)) { i -> all++; if (level[i] - white in -1..1) same++ }
        return same * 2 >= all
    }

    /** Whether most of what is next to [b] is darker, or not dark at all. */
    private fun raised(b: Box, white: Int): Boolean {
        var all = 0
        var other = 0
        around(b) { i -> all++; if (kind[i] == LIGHT || level[i] <= white - 4) other++ }
        return other * 100 >= all * 70
    }

    /** Light strokes on the dark, away from the round corners. The system has made that text light, and on white it would be lost. */
    private fun hasText(b: Box): Boolean {
        val inner = Box(b.left + edge, b.top + edge, b.right - edge, b.bottom - edge)
        return !inner.isEmpty && count(inner) { uneven[it] > 90 && level[it] < 200 && !coloured(it) } * 100 > b.area * 2
    }

    private fun coloured(i: Int): Boolean { val c = seen[i]; return level[i] - min(c and 255, min(c shr 8 and 255, c shr 16 and 255)) > 40 }

    private val counts = IntArray(LIMIT + 1)

    /** The lightest level that a good part of [b] has. */
    private fun commonest(b: Box): Int {
        counts.fill(0)
        count(b) { if (kind[it] == FLAT || kind[it] == BAR) counts[level[it]]++; false }
        val best = counts.indices.maxBy { counts[it] }
        for (l in LIMIT downTo best + 1) if (counts[l] * 3 >= counts[best] && counts[l] * 20 >= b.area) return l
        return if (counts[best] * 100 >= b.area * 6) best else 0
    }

    private inline fun around(b: Box, cell: (Int) -> Unit) {
        val from = max(0, b.left)
        val to = min(across, b.right)
        if (b.top > 0) for (x in from until to) cell((b.top - 1) * across + x)
        if (b.bottom < down) for (x in from until to) cell(b.bottom * across + x)
        if (b.left > 0) for (y in b.top until b.bottom) cell(y * across + b.left - 1)
        if (b.right < across) for (y in b.top until b.bottom) cell(y * across + b.right)
    }

    /** The background that goes most of the way around, or -1. */
    private fun around(b: Box, percent: Int): Int {
        counts.fill(0)
        var all = 0
        around(b) { i -> all++; if (kind[i] == FLAT || kind[i] == BAR) counts[level[i]]++ }
        val best = counts.indices.maxBy { counts[it] }
        return if (counts[best] * 100 >= all * percent) best else -1
    }

    /** The cells at the edge are a mix with what is next to them. The drawing leaves out whatever is not dark. */
    private fun grown(cells: Cells, b: Box) = cells.pixels(Box(max(0, b.left - 1), max(0, b.top - 1), min(across, b.right + 1), min(down, b.bottom + 1)))

    private fun wider(b: Box) = Box(b.left - 1, b.top - 1, b.right + 1, b.bottom + 1).and(Box(0, 0, across, down))

    /** The mix in the cells next to [b] tells where in them the edge is. */
    private fun edges(cells: Cells, b: Box, page: Int, white: Int): Box {
        val inner = cells.pixels(b)
        fun part(at: (Int) -> Int, from: Int, to: Int): Int {
            val values = ArrayList<Int>()
            for (n in from + (to - from) / 4 until to - (to - from) / 4) at(n).let { if (it >= 0 && kind[it] != LIGHT) values += level[it] }
            if (values.isEmpty()) return 0
            values.sort()
            return ((values[values.size / 2] - page).coerceIn(0, white - page) * cell + (white - page) / 2) / (white - page)
        }
        val left = part({ if (b.left > 0) it * across + b.left - 1 else -1 }, b.top, b.bottom)
        val right = part({ if (b.right < across) it * across + b.right else -1 }, b.top, b.bottom)
        val up = part({ if (b.top > 0) (b.top - 1) * across + it else -1 }, b.left, b.right)
        val low = part({ if (b.bottom < down) b.bottom * across + it else -1 }, b.left, b.right)
        return Box(inner.left - left - NEAR / 2, inner.top - up - NEAR / 2, inner.right + right + NEAR / 2, inner.bottom + low + NEAR / 2)
    }

    /** Connected cells. Rows are cut into runs first, as there are few of them, and the runs that touch are joined. */
    private inner class Areas {
        private val room = size / 2 + down
        private val parent = IntArray(room)
        private val from = IntArray(room)
        private val to = IntArray(room)
        private val left = IntArray(room)
        private val right = IntArray(room)
        private val upper = IntArray(room)
        private val lower = IntArray(room)
        private val first = IntArray(room)
        val count = IntArray(room)
        val most = IntArray(room) // The greatest unevenness
        val found = ArrayList<Int>()

        fun box(a: Int) = Box(left[a], upper[a], right[a], lower[a])
        fun level(a: Int) = level[first[a]]

        private fun root(a: Int): Int { var r = a; while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }; return r }

        private fun same(a: Int, b: Int) = level[a] - level[b] in -1..1

        /** @param exact whether only cells of the same level belong together */
        fun collect(one: Byte, other: Byte = one, exact: Boolean = false) {
            val kind = kind
            val level = level
            val uneven = uneven
            val from = from
            val to = to
            val across = across
            var runs = 0
            var above = 0 // The runs of the row above are from here to [current]
            var current = 0
            for (y in 0 until down) {
                val row = y * across
                var x = 0
                val start = runs
                while (x < across) {
                    val k = kind[row + x]
                    if (k != one && k != other) { x++; continue }
                    val begin = x++
                    while (x < across && (kind[row + x] == one || kind[row + x] == other) && (!exact || level[row + x - 1] - level[row + x] in -1..1)) x++
                    val r = runs++
                    parent[r] = r; from[r] = begin; to[r] = x; left[r] = begin; right[r] = x; upper[r] = y; lower[r] = y + 1; first[r] = row + begin; count[r] = x - begin
                    var high = 0
                    for (i in row + begin until row + x) if (uneven[i] > high) high = uneven[i]
                    most[r] = high
                }
                var a = above
                for (r in start until runs) {
                    while (a < current && to[a] <= from[r]) a++
                    var o = a
                    while (o < current && from[o] < to[r]) {
                        val at = max(from[o], from[r])
                        if (!exact || same(row - across + at, row + at)) join(root(o), root(r))
                        o++
                    }
                }
                above = start
                current = runs
            }
            found.clear()
            for (r in 0 until runs) if (parent[r] == r && count[r] >= 3) found += r
        }

        private fun join(a: Int, b: Int) {
            if (a == b) return
            val into = if (count[a] >= count[b]) a else b
            val other = if (into == a) b else a
            parent[other] = into
            left[into] = min(left[a], left[b]); right[into] = max(right[a], right[b]); upper[into] = min(upper[a], upper[b]); lower[into] = max(lower[a], lower[b])
            most[into] = max(most[a], most[b])
            count[into] = count[a] + count[b]
        }
    }

    companion object {
        /** Nothing brighter than this is touched. The system's darkest surfaces are at 0, 18 and 33 of 255. */
        const val LIMIT = 40
        const val NEAR = 8
        private const val MIN_WHITE = 12
        private const val DEFAULT_WHITE = 18
        private const val BLACK = 6
        private const val LIGHT: Byte = 0
        private const val FLAT: Byte = 1
        private const val SHAPE: Byte = 2
        private const val BAR: Byte = 3 // Black
    }
}
