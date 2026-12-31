package com.home.umbra

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Draws what the system makes of a light page: the page is at 18 of 255, white tiles at 33, and photos are below that. */
class MendTest {
    private val width = 1080
    private val height = 2340
    private val page = grey(18)
    private val red = 0x6C6CFF
    private val mend = Mend(width, height, 2.625f, 100)
    private val side = mend.cell
    private fun find(at: (Int, Int) -> Int) = mend.find(cells(at))
    private val none = emptyList<Mend.Spot>()

    private fun grey(level: Int) = level * 0x10101
    private fun Box.has(x: Int, y: Int) = x in left until right && y in top until bottom
    private fun Box.inset(by: Int) = Box(left + by, top + by, right - by, bottom - by)

    private fun cells(at: (Int, Int) -> Int) = Cells(width, height, IntArray((width / side) * (height / side)) { i ->
        val x = (i % (width / side)) * width / (width / side)
        val y = (i / (width / side)) * height / (height / side)
        val taps = listOf(side / 4, side * 3 / 4).flatMap { dy -> listOf(side / 4 to dy, side * 3 / 4 to dy) }.map { (dx, dy) -> at(x + dx, y + dy) }
        var out = 0
        var uneven = 0
        for (shift in listOf(0, 8, 16)) {
            val c = taps.map { it shr shift and 255 }
            out = out or (c.sum() / 4 shl shift)
            uneven = maxOf(uneven, c.max() - c.min())
        }
        out or (uneven shl 24)
    }, side)

    /** Something dark on what was white. */
    private fun photo(x: Int, y: Int, box: Box, white: Int): Int {
        val inner = Box(box.left + box.width / 6, box.top + box.height / 3, box.right - box.width / 6, box.bottom - box.height / 3)
        return grey(if (inner.has(x, y)) 1 + (x / 5 * 7 + y / 5 * 3) % (white / 2) else white)
    }

    private val card = Box(170, 420, 900, 1600)
    private val tile = Box(203, 661, 531, 1097)
    private val other = Box(560, 661, 890, 1097)
    private fun onCard(x: Int, y: Int, box: Box = tile) = if (box.has(x, y)) photo(x, y, box, 18) else if (card.has(x, y)) red else page
    private fun onPage(x: Int, y: Int) = if (tile.has(x, y)) photo(x, y, tile, 33) else page

    @Test fun findsATileOnAColouredCard() {
        val spot = find(::onCard).single()
        assertTrue(spot.tile && spot.white == 18 && spot.box.and(tile) == tile && spot.box.width - tile.width <= 32)
    }

    @Test fun findsATileThatIsLighterThanThePage() {
        val spot = find(::onPage).single()
        assertTrue(spot.tile && spot.page == 18 && spot.white == 33 && spot.box.and(tile) == tile)
        for ((a, b) in listOf(spot.box.left to tile.left, spot.box.top to tile.top, spot.box.right to tile.right, spot.box.bottom to tile.bottom)) assertTrue("$a, not $b", a - b in -Mend.NEAR..Mend.NEAR)
    }

    @Test fun emptyTilesAreLikeTheirNeighbours() {
        assertEquals(none, mend.find(cells { x, y -> if (other.has(x, y)) grey(33) else page }))
        assertEquals(2, mend.find(cells { x, y -> if (other.has(x, y)) grey(33) else onPage(x, y) }).size)
        assertEquals(none, mend.find(cells { x, y -> if (tile.has(x, y)) page else onCard(x, y) }))
        assertEquals(2, mend.find(cells { x, y -> if (other.has(x, y)) page else onCard(x, y) }).size)
    }

    @Test fun findsAPhotoWithoutATile() {
        val spot = mend.find(cells { x, y -> if (tile.has(x, y)) grey(1 + (x / 6 * 5 + y / 6 * 11) % 17) else page }).single()
        assertTrue(spot.tile && spot.box.and(tile) == tile)
    }

    @Test fun leavesCardsWithText() {
        // The system has made the text light, so on white it could not be read
        val text = { x: Int, y: Int -> tile.inset(30).has(x, y) && y / 20 % 3 == 0 && (x / 6 + y / 9) % 2 == 0 }
        assertEquals(none, mend.find(cells { x, y -> if (text(x, y)) grey(240) else if (tile.has(x, y)) grey(33) else page }))
        assertEquals(none, mend.find(cells { x, y -> if (text(x, y)) grey(240) else if (tile.has(x, y)) page else onCard(x, y) }))
    }

    @Test fun findsIconsOnBlack() {
        val icon = Box(290, 2215, 352, 2280)
        val light = Box(720, 2215, 800, 2280)
        val spot = find { x, y -> if (icon.has(x, y) && !icon.inset(8).has(x, y)) grey(17) else if (light.has(x, y) && y / 9 % 2 == 0) grey(254) else if (y > 2190) 0 else page }.single()
        assertTrue(!spot.tile && spot.box.and(icon) == icon)
    }

    @Test fun leavesCornersOfButtons() {
        val button = Box(600, 300, 900, 380)
        assertEquals(none, mend.find(cells { x, y -> if (button.has(x, y) && (x - 600 + y - 300 > 24) && (900 - x + y - 300 > 24)) 0 else page }))
    }

    @Test fun leavesDarkThingsInAPhoto() {
        val ball = { x: Int, y: Int -> (x - 540) * (x - 540) + (y - 900) * (y - 900) < 250 * 250 }
        assertEquals(none, find { x, y -> if (ball(x, y)) grey(12 + (x / 9 + y / 7) % 12) else grey(150 + (x + y) % 60) })
    }

    @Test fun leavesTheStatusBarAndPagesWithoutPhotos() {
        assertEquals(none, mend.find(cells { x, y -> if (x in 140..190 && y in 24..80 && x / 8 % 2 == 0) grey(17) else 0 }))
        assertEquals(none, mend.find(cells { _, _ -> 0 }))
        assertEquals(none, mend.find(cells { _, _ -> page }))
        assertEquals(none, mend.find(cells { x, y -> if (tile.has(x, y)) grey((x * 7 + y * 3) % 200 + 40) else grey(255) }))
    }

    @Test fun keepsATileWhileItMoves() {
        for (white in listOf(18, 33)) {
            var spots = none
            for (step in 0..60) {
                val moved = tile.moved(step * 7, step * 3)
                spots = mend.find(cells { x, y -> if (moved.has(x, y)) photo(x, y, moved, white) else if (white == 18) red else page }, spots)
                assertTrue("$white lost at step $step", spots.any { it.tile && it.box.and(moved).area >= moved.area * .97 })
            }
        }
    }
}
