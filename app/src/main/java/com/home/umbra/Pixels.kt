package com.home.umbra

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A rectangle on the screen. Right and bottom are just outside it. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val isEmpty get() = width <= 0 || height <= 0
    val area get() = if (isEmpty) 0 else width * height

    fun and(o: Box) = Box(max(left, o.left), max(top, o.top), min(right, o.right), min(bottom, o.bottom))
    fun moved(dx: Int, dy: Int) = Box(left + dx, top + dy, right + dx, bottom + dy)
    /** Whether more than half of [o] is in here. */
    fun covers(o: Box) = and(o).area * 2 > o.area
}

/** Samples of every row, [COLUMNS] each. Enough to follow what moves. Colours have red in the lowest byte, as OpenGL returns them. */
class Rows(val width: Int, val height: Int, val pixels: IntArray) {
    /** Whether row [y] has only [colour] between [left] and [right]. */
    fun rowIs(y: Int, left: Int, right: Int, colour: Int): Boolean {
        if (y !in 0 until height) return true
        for (x in (left * COLUMNS + width - 1) / width until right * COLUMNS / width) {
            if (Pixels.distance(pixels[y * COLUMNS + x], colour) > 6) return false
        }
        return true
    }

    /** Which part of [box] is dark, from 0 to 1. */
    fun darkness(box: Box): Float {
        var dark = 0
        var all = 0
        val step = max(1, box.height / 64)
        for (y in max(0, box.top) until min(height, box.bottom) step step) for (x in box.left * COLUMNS / width until box.right * COLUMNS / width) {
            if (Pixels.light(pixels[y * COLUMNS + x]) < .4f) dark++
            all++
        }
        return if (all == 0) 0f else dark.toFloat() / all
    }

    /** How many rows from the top or the bottom are dark already, as the system's bars often are. */
    fun darkEdge(fromTop: Boolean, most: Int): Int {
        for (n in 0 until most) if (darkness(if (fromTop) Box(0, n, width, n + 1) else Box(0, height - 1 - n, width, height - n)) <= .5f) return n
        return most
    }

    /** Which part of the screen has a plain light colour, from 0 to 1. */
    fun lightness(): Float {
        var light = 0
        var all = 0
        for (y in 0 until height step max(1, height / 64)) for (x in 0 until COLUMNS) {
            if (Pixels.light(pixels[y * COLUMNS + x]) > .85f) light++
            all++
        }
        return light.toFloat() / all
    }

    /** Whether this is a page in dark colours, and not just a dark photo: a good part of it has one single dark colour. */
    fun isDarkPage(): Boolean {
        val counts = HashMap<Int, Int>()
        var all = 0
        for (y in 0 until height step max(1, height / 64)) for (x in 0 until COLUMNS) {
            counts.merge(pixels[y * COLUMNS + x] and Pixels.RGB, 1, Int::plus)
            all++
        }
        val (main, count) = counts.maxBy { it.value }
        return Pixels.light(main) < .3f && count * 10 > all * 3
    }

    /** The colour that nearly all of the screen has, if there is one. */
    fun plainColour(): Int? {
        val first = pixels[(height / 4) * COLUMNS + COLUMNS / 4] and Pixels.RGB
        var same = 0
        var all = 0
        for (y in height / 20 until height * 19 / 20 step max(1, height / 64)) for (x in 0 until COLUMNS) {
            if (Pixels.distance(pixels[y * COLUMNS + x], first) <= 4) same++
            all++
        }
        return first.takeIf { same * 10 > all * 8 }
    }

    /** A QR code or barcode: nothing but black and white, in many changes. Scanners need it as it is. */
    fun isCode(box: Box): Boolean {
        val from = (box.left * COLUMNS + width - 1) / width
        val to = box.right * COLUMNS / width
        if (to - from < 4) return false
        var black = 0
        var white = 0
        var all = 0
        var changes = 0
        for (y in max(0, box.top) until min(height, box.bottom) step 2) for (x in from until to) {
            val light = Pixels.light(pixels[y * COLUMNS + x])
            if (light < .15f) black++ else if (light > .85f) white++
            if (x > from && abs(light - Pixels.light(pixels[y * COLUMNS + x - 1])) > .6f) changes++
            all++
        }
        return all > 0 && (black + white) * 100 > all * 93 && black * 100 in all * 25..all * 65 && changes * 100 > all * 25
    }

    companion object { const val COLUMNS = 32 }
}

/** The screen in small: the average of each cell of about [CELL] by [CELL] pixels, with its unevenness in the highest byte. */
class Cells(val width: Int, val height: Int, val colours: IntArray, side: Int = CELL) {
    val across = width / side
    val down = height / side

    fun of(box: Box) = Box(box.left * across / width, box.top * down / height, (box.right * across + width - 1) / width, (box.bottom * down + height - 1) / height)
        .and(Box(0, 0, across, down))

    /** Up to [side] by [side] cells spread over [box]. */
    fun samples(box: Box, side: Int = 16): IntArray {
        val c = of(box)
        if (c.isEmpty) return IntArray(0)
        val nx = min(side, c.width)
        val ny = min(side, c.height)
        return IntArray(nx * ny) { colours[(c.top + (it / nx) * c.height / ny) * across + c.left + (it % nx) * c.width / nx] and Pixels.RGB }
    }

    /** Only the cells that are in [box] as a whole. */
    fun inside(box: Box) = Box((box.left * across + width - 1) / width, (box.top * down + height - 1) / height, box.right * across / width, box.bottom * down / height)

    fun pixels(c: Box) = Box(c.left * width / across, c.top * height / down, c.right * width / across, c.bottom * height / down)

    companion object {
        const val CELL = 8
        fun across(width: Int) = width / CELL
        fun down(height: Int) = height / CELL
    }
}

/** Decisions made from the pixels of the screen. */
object Pixels {
    const val RGB = 0xFFFFFF

    fun light(c: Int) = (.2126f * (c and 255) + .7152f * (c shr 8 and 255) + .0722f * (c shr 16 and 255)) / 255

    fun distance(a: Int, b: Int) =
        max(abs((a and 255) - (b and 255)), max(abs((a shr 8 and 255) - (b shr 8 and 255)), abs((a shr 16 and 255) - (b shr 16 and 255))))

    /** A photo has many colours, while text, buttons and simple logos are blends of two. */
    fun isPhoto(samples: IntArray): Boolean {
        if (samples.size < 20) return false
        val counts = countColours(samples)
        val main = counts.values.max()
        if (counts.size >= 10 && main < samples.size * .35 && counts.size * 20 >= samples.size) return true // Also without colour
        return counts.size * 10 >= samples.size && main < samples.size * .85 && notBlends(samples) * 10 >= samples.size
    }

    /** For what the app says is a picture and is not small: often a product on white. An empty frame with an icon is refused. */
    fun isPicture(samples: IntArray): Boolean {
        val counts = countColours(samples)
        return samples.size >= 20 && counts.size >= 8 && counts.values.max() < samples.size * .92
    }

    /** How many samples are not a mix of the main colour and the one that differs the most from it. */
    private fun notBlends(samples: IntArray): Int {
        val main = samples.groupBy { it shr 4 and 0x0F0F0F }.values.maxBy { it.size }.first()
        val other = samples.maxBy { distance(it, main) }
        val length = distance(main, other).coerceAtLeast(1)
        return samples.count { c ->
            val part = distance(c, main).toFloat() / length
            (0..16 step 8).any { abs((main shr it and 255) + part * ((other shr it and 255) - (main shr it and 255)) - (c shr it and 255)) > 20 }
        }
    }

    private fun countColours(samples: IntArray) = HashMap<Int, Int>().apply { for (c in samples) merge(c shr 4 and 0x0F0F0F, 1, Int::plus) }

    /** Finds photos by their pixels alone. The edges are right to about one cell. They do not go on outside [within]. */
    fun findPhotos(cells: Cells, minSize: Int, within: Box = Box(0, 0, cells.width, cells.height)): List<Box> {
        val w = cells.across
        val h = cells.down
        val colours = cells.colours
        fun same(a: Int, b: Int) = distance(colours[a], colours[b]) <= 2
        // Surfaces that an app draws have exactly one colour, which hardly happens in a photo
        val busy = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val flat = colours[i] ushr 24 <= 2 && (x > 0 && same(i, i - 1) || x < w - 1 && same(i, i + 1)) && (y > 0 && same(i, i - w) || y < h - 1 && same(i, i + w))
            busy[i] = !flat
        }
        // Lines and text have gaps, so only what is dense over a larger square counts
        val sums = IntArray((w + 1) * (h + 1))
        for (y in 0 until h) for (x in 0 until w) {
            sums[(y + 1) * (w + 1) + x + 1] = (if (busy[y * w + x]) 1 else 0) + sums[y * (w + 1) + x + 1] + sums[(y + 1) * (w + 1) + x] - sums[y * (w + 1) + x]
        }
        val dense = BooleanArray(w * h)
        for (y in 0..h - SQUARE) for (x in 0..w - SQUARE) {
            val count = sums[(y + SQUARE) * (w + 1) + x + SQUARE] - sums[y * (w + 1) + x + SQUARE] - sums[(y + SQUARE) * (w + 1) + x] + sums[y * (w + 1) + x]
            if (count * 100 >= SQUARE * SQUARE * 88) for (dy in 0 until SQUARE) for (dx in 0 until SQUARE) {
                val i = (y + dy) * w + x + dx
                dense[i] = dense[i] || busy[i]
            }
        }
        val found = ArrayList<Box>()
        val limit = cells.inside(within)
        connected(dense, w, h) { all, _ ->
            val part = all.and(limit) // The bar at the edge would connect what is next to each other
            val box = cells.pixels(part)
            if (!part.isEmpty && box.width >= minSize && box.height >= minSize && isPhoto(cells.samples(box)) && found.none { it.covers(box) }) {
                found += cells.pixels(grow(cells, part, limit)).takeIf { isPhoto(cells.samples(it)) } ?: box
            }
        }
        return found
    }

    /** Large surfaces that are dark already, such as a coloured header. Inverting them would make them light. */
    fun findDarkPanels(cells: Cells, minHeight: Int): List<Box> {
        val dark = BooleanArray(cells.colours.size) { light(cells.colours[it]) < .35f }
        val found = ArrayList<Box>()
        connected(dark, cells.across, cells.down) { part, count ->
            val box = cells.pixels(part)
            if (box.height >= minHeight && box.width * 5 >= cells.width * 2 && count * 10 >= part.area * 6) found += box
        }
        return found
    }

    /** Calls [each] with the bounds and size of every connected part of [set], which is empty afterwards. */
    private inline fun connected(set: BooleanArray, w: Int, h: Int, each: (Box, Int) -> Unit) {
        val stack = IntArray(w * h)
        for (start in set.indices) {
            if (!set[start]) continue
            var left = w; var top = h; var right = 0; var bottom = 0; var size = 0; var count = 0
            stack[size++] = start
            set[start] = false
            while (size > 0) {
                val i = stack[--size]
                val x = i % w
                val y = i / w
                count++
                left = min(left, x); right = max(right, x + 1); top = min(top, y); bottom = max(bottom, y + 1)
                if (x > 0 && set[i - 1]) { set[i - 1] = false; stack[size++] = i - 1 }
                if (x < w - 1 && set[i + 1]) { set[i + 1] = false; stack[size++] = i + 1 }
                if (y > 0 && set[i - w]) { set[i - w] = false; stack[size++] = i - w }
                if (y < h - 1 && set[i + w]) { set[i + w] = false; stack[size++] = i + w }
            }
            each(Box(left, top, right, bottom), count)
        }
    }

    /** Photos have calm parts as well, so what was found goes on until there is a line of one colour. */
    private fun grow(cells: Cells, start: Box, limit: Box): Box {
        fun plain(line: IntProgression): Boolean {
            val middle = cells.colours[line.first + line.count() / 2 * line.step]
            val other = line.count { distance(cells.colours[it], middle) > 2 || cells.colours[it] ushr 24 > 2 }
            return other * 20 <= line.count()
        }
        val w = cells.across
        var (left, top, right, bottom) = start
        while (true) {
            val before = Box(left, top, right, bottom)
            if (left > limit.left && !plain(top * w + left - 1..(bottom - 1) * w + left - 1 step w)) left--
            if (right < limit.right && !plain(top * w + right..(bottom - 1) * w + right step w)) right++
            if (top > limit.top && !plain((top - 1) * w + left until (top - 1) * w + right)) top--
            if (bottom < limit.bottom && !plain(bottom * w + left until bottom * w + right)) bottom++
            if (before == Box(left, top, right, bottom)) return before
        }
    }

    private const val SQUARE = 7
}
