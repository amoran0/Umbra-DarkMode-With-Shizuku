package com.home.umbra

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** Draws a page like a shop's: a white list with photos and text, under a fixed bar. */
class PixelsTest {
    private val width = 1080
    private val height = 2340
    private val white = Pixels.RGB
    private val barHeight = 230

    private fun noise(x: Int, y: Int): Int = Random(x * 7919 + y).nextInt() and Pixels.RGB

    /** Photos of 487 by 672 in two columns, every 810 pixels, and text between them. */
    private fun colour(x: Int, y: Int, scroll: Int): Int {
        if (y < barHeight) return if (y in 100..200 && x in 100..900) 0xF0F0F0 else white
        val inPage = y + scroll - 684
        val row = Math.floorDiv(inPage, 810)
        val inRow = Math.floorMod(inPage, 810)
        val column = when (x) { in 42 until 529 -> 0; in 550 until 1038 -> 1; else -> return white }
        if (inRow < 672) { // Smooth, like a photo, with some noise
            val seed = row * 2 + column
            val n = noise(x / 4 + 1000 * seed, inRow / 4) and 0x1F1F1F
            return (((x / 3 + seed * 40) and 0x7F) or (((inRow / 5 + seed * 25) and 0x7F) shl 8) or (((x + inRow) / 9 and 0x7F) shl 16)) + n
        }
        return if (inRow in 700..736 && noise(x / 6, row * 37 + (inRow - 700) / 6) and 1 == 0) 0x222222 else white
    }

    private inner class Screen(val scroll: Int, val aside: Int = 0, val colour: (Int, Int, Int) -> Int = ::colour) {
        private fun at(x: Int, y: Int) = colour(x - aside, y, scroll)
        val rows = Rows(width, height, IntArray(Rows.COLUMNS * height) { at(((it % Rows.COLUMNS + .5f) * width / Rows.COLUMNS).toInt(), it / Rows.COLUMNS) })
        val columns = IntArray(Tracker.ROWS * width) { at(it % width, ((it / width + .5f) * height / Tracker.ROWS).toInt()) }
        val cells by lazy {
            val across = Cells.across(width)
            val down = Cells.down(height)
            Cells(width, height, IntArray(across * down) { i ->
                val x = (i % across) * width / across
                val y = (i / across) * height / down
                val taps = listOf(2 to 2, 6 to 2, 2 to 6, 6 to 6).map { (dx, dy) -> at(x + dx, y + dy) }
                var out = 0
                var uneven = 0
                for (shift in listOf(0, 8, 16)) {
                    val c = taps.map { it shr shift and 255 }
                    out = out or (c.sum() / 4 shl shift)
                    uneven = maxOf(uneven, c.max() - c.min())
                }
                out or (uneven shl 24)
            })
        }
    }

    private var last: Screen? = null
    private fun Tracker.step(screen: Screen) {
        step(screen.rows) { previous -> (if (previous) last!! else screen).columns }
        last = screen
    }
    private fun Tracker.look(screen: Screen) = add(find(search(screen.cells)))
    private fun Motion.step(screen: Screen) = step(screen.rows.pixels, Rows.COLUMNS) { line, s -> line * Rows.COLUMNS + s }

    private fun expected(scroll: Int) = (-1..4).flatMap { row -> listOf(42 to 529, 550 to 1038).map { (l, r) -> Box(l, 684 + row * 810 - scroll, r, 684 + row * 810 - scroll + 672) } }
        .map { it.and(Box(0, barHeight, width, height)) }.filter { it.height > 110 }

    private fun assertClose(expected: List<Box>, actual: List<Box>, tolerance: Int) {
        for (e in expected) assertTrue("$e not in $actual", actual.any {
            abs(it.left - e.left) <= tolerance && abs(it.top - e.top) <= tolerance && abs(it.right - e.right) <= tolerance && abs(it.bottom - e.bottom) <= tolerance
        })
    }

    /** Too large by up to two cells is fine, as the drawing cuts off the surroundings. Too small is not. */
    private fun assertFollowed(expected: List<Box>, tracker: Tracker) {
        val visible = tracker.photos.map { it.box.and(tracker.area) }
        for (e in expected) assertTrue("$e not in $visible", visible.any { it.and(e) == e && it.width - e.width <= 32 && it.height - e.height <= 32 })
    }

    @Test fun findsPhotosAndNotText() {
        val found = Pixels.findPhotos(Screen(0).cells, 110)
        assertClose(expected(0), found, 10)
        assertEquals(expected(0).size, found.size)
    }

    /** A photo that fades in, with calm sides that look like a surface. */
    @Test fun findsAllOfAPhotoWithCalmParts() {
        val photo = Box(550, 684, 1038, 1356)
        val found = Pixels.findPhotos(Screen(0) { x, y, _ ->
            val inside = x in photo.left until photo.right && y in photo.top until photo.bottom
            val shade = 200 + (y - photo.top) / 40
            if (!inside) white else if (x in 680 until 900) colour(x, y, 0) else shade or (shade shl 8) or (shade - 20 shl 16)
        }.cells, 110)
        assertEquals(1, found.size)
        assertClose(listOf(photo), found, 10)
    }

    /** Photos that are cut off by the bar at the bottom, whose line goes all the way across. */
    @Test fun doesNotConnectNeighboursAtTheEdge() {
        val list = Box(0, barHeight, width, 2148)
        val cells = Screen(0) { x, y, _ -> if (y < 2148) colour(x, y, 0) else if (y < 2151) 0x808080 else white }.cells
        val found = Pixels.findPhotos(cells, 110, list)
        assertClose(expected(0).map { it.and(list) }.filter { it.height > 110 }, found, 10)
        assertTrue("$found", found.all { it.width < 520 })
    }

    @Test fun leavesEmptyFramesOut() {
        val placeholder = IntArray(256) { if (it in 100..108) 0x909090 + 0x080808 * (it - 100) else white }
        assertFalse(Pixels.isPicture(placeholder))
    }

    @Test fun measuresScrollingToThePixel() {
        val motion = Motion(height)
        assertEquals(0, motion.step(Screen(0)))
        assertEquals(-37, motion.step(Screen(37)))
        assertEquals(-400, motion.step(Screen(437)))
        assertEquals(11, motion.step(Screen(426)))
        assertTrue(motion.movedFrom >= 100)
        assertEquals(0, motion.step(Screen(426)))
        assertEquals(0f, motion.changed)
    }

    @Test fun keepsUpWithPhotosThatScroll() {
        val tracker = Tracker(width, height, 2.75f)
        val start = Screen(0)
        tracker.step(start)
        tracker.correct(expected(0).map { Tracker.Spot(it, true) }, Box(0, barHeight, width, height), start.cells, start.rows)
        var scroll = 0
        for (step in listOf(9, 60, 140, 200, 180, 90, 33, 5, -20, -300, -80)) {
            scroll += step
            val screen = Screen(scroll)
            tracker.step(screen)
            tracker.look(screen)
            assertFollowed(expected(scroll), tracker)
        }
    }

    /** What leaves at the top moves on, so nothing stays behind there. */
    @Test fun keepsUpWithPhotosThatLeave() {
        val tracker = Tracker(width, height, 2.75f)
        val start = Screen(0)
        tracker.step(start)
        tracker.correct(expected(0).map { Tracker.Spot(it, true) }, Box(0, barHeight, width, height), start.cells, start.rows)
        for (scroll in 60..1140 step 60) {
            tracker.step(Screen(scroll))
            val ends = (-1..2).map { 684 + 672 + it * 810 - scroll } + height
            assertTrue("$scroll", tracker.photos.isNotEmpty() && tracker.photos.all { it.box.bottom in ends })
        }
    }

    /** A carousel whose header fades to another colour, above a photo that stands still. */
    @Test fun keepsWhatStandsStillBelowACarousel() {
        val still = Box(100, 1700, 500, 2100)
        fun page(slide: Int, shade: Int) = Screen(0) { x, y, _ ->
            when {
                y < 400 -> 0x101010 * (shade and 7) + 0x203040
                y < 1500 -> { val u = x + slide; if (u % 540 in 40..500 && y in 700..1300) colour(x = 42 + u % 480, y = 700 + (y - 700), scroll = 810 * (u / 540)) else white }
                x in still.left until still.right && y in still.top until still.bottom -> colour(60 + (x - 100), 700 + (y - 1700), 0)
                y in 2200..2210 && x < 100 + slide * 3 -> 0x202020 // Its progress is shown below all of this
                else -> white
            }
        }
        val tracker = Tracker(width, height, 2.625f)
        tracker.step(page(0, 0))
        assertTrue(tracker.newPage)
        tracker.look(page(0, 0))
        assertTrue(tracker.photos.any { it.box.covers(still) })
        for (i in 1..12) {
            tracker.step(page(i * 23, i))
            assertTrue("$i ${tracker.photos.map { it.box }}", tracker.photos.any { it.box.covers(still) && kotlin.math.abs(it.box.left - still.left) < 20 })
            assertFalse("$i", tracker.newPage)
        }
    }

    /** What is found has to pass the check of the next search, or it would come and go. */
    @Test fun findsTheSameTwice() {
        val tracker = Tracker(width, height, 2.625f)
        tracker.step(Screen(0))
        tracker.look(Screen(0))
        val first = tracker.photos.map { it.id }
        tracker.step(Screen(0))
        tracker.look(Screen(0))
        assertEquals(first, tracker.photos.map { it.id })
    }

    @Test fun tellsADarkPageFromADarkPhoto() {
        assertTrue(Screen(0) { x, y, _ -> if (y % 60 < 30 && noise(x / 6, y / 6) and 1 == 0) white else 0x1A1A1A }.rows.isDarkPage())
        assertFalse(Screen(0) { x, y, _ -> noise(x / 4, y / 4) and 0x3F3F3F }.rows.isDarkPage())
        assertFalse(Screen(0).rows.isDarkPage())
    }

    @Test fun findsTheSizeOfDarkBars() {
        val rows = Screen(0) { _, y, _ -> if (y >= height - 44 || y < 84) 0 else white }.rows
        assertEquals(84, rows.darkEdge(true, 150))
        assertEquals(44, rows.darkEdge(false, 150))
        assertEquals(0, Screen(0) { _, _, _ -> white }.rows.darkEdge(false, 150))
    }

    @Test fun placesWhatWasFoundLateWhereItIsNow() {
        val tracker = Tracker(width, height, 2.75f)
        tracker.step(Screen(0))
        tracker.step(Screen(330)) // The third row has just come into view
        val search = tracker.search(Screen(330).cells)
        tracker.step(Screen(390))
        tracker.step(Screen(450))
        tracker.add(tracker.find(search))
        assertEquals(6, expected(450).count { it.top > barHeight })
        assertFollowed(expected(450).filter { it.top > barHeight }, tracker)
    }

    @Test fun followsPhotosToTheSide() {
        val tracker = Tracker(width, height, 2.75f)
        val start = Screen(0)
        tracker.step(start)
        tracker.look(start)
        var aside = 0
        for (step in listOf(-10, -40, -90, -60)) {
            aside += step
            tracker.step(Screen(0, aside))
            assertFollowed(expected(0).map { it.moved(aside, 0) }.filter { it.left >= 0 }, tracker)
        }
    }

    @Test fun forgetsPhotosOnAnotherPage() {
        val tracker = Tracker(width, height, 2.75f)
        val start = Screen(0)
        tracker.step(start)
        val late = tracker.search(start.cells)
        tracker.look(start)
        assertFalse(tracker.photos.isEmpty())
        val other = Screen(0) { x, y, _ -> if (y % 60 < 30 && noise(x / 6, y / 6) and 1 == 0) 0x222222 else white }
        tracker.step(other)
        tracker.add(tracker.find(late))
        tracker.look(other)
        assertTrue(tracker.photos.isEmpty())
    }

    @Test fun leavesDarkHeadersAsTheyAre() {
        val header = Box(0, 0, width, 400)
        val cells = Screen(0) { x, y, _ -> if (y < 400) (if (y in 300..340 && x in 100..500 && noise(x / 6, y / 6) and 1 == 0) white else 0x402010) else if (y in 900..930) 0 else white }.cells
        assertClose(listOf(header), Pixels.findDarkPanels(cells, 150), 10)
        assertEquals(1, Pixels.findDarkPanels(cells, 150).size)
    }

    @Test fun recognisesCodes() {
        val code = Box(200, 600, 880, 1280)
        val screen = Screen(0) { x, y, _ -> if (x in 200 until 880 && y in 600 until 1280 && noise(x / 24, y / 24) and 1 == 0) 0 else white }
        assertTrue(screen.rows.isCode(code))
        val text = Screen(0) { x, y, _ -> if (y % 60 < 30 && noise(x / 6, y / 6) and 3 == 0) 0x222222 else white }
        assertFalse(text.rows.isCode(code))
        assertFalse(Screen(0).rows.isCode(Box(42, 684, 529, 1356)))
    }

    @Test fun leavesTextAndButtonsOut() {
        val blends = IntArray(256) { val v = 255 - (it * 37 % 200); v or (v shl 8) or (v shl 16) }.also { it.fill(white, 0, 130) }
        assertFalse(Pixels.isPhoto(blends))
        val button = IntArray(256) { if (it % 9 == 0) 0x15C1AF + 0x080808 * (it % 5) else 0x15C1AF }
        assertFalse(Pixels.isPhoto(button))
    }
}
