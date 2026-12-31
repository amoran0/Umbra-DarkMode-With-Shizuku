package com.home.umbra

/**
 * Finds out how far things have moved between two pictures, to the pixel. The pictures are [length] lines, each with some
 * samples across the direction of the movement. Lines that are equal to one at another place vote for that distance.
 */
class Motion(private val length: Int) {
    private var before = LongArray(length * 2)
    private var now = LongArray(length * 2)
    private val keys = LongArray(TABLE)
    private val places = IntArray(TABLE)
    private val votes = IntArray(length * 2)
    private var first = true

    /** Part of the lines that are not what they were, and where they are. */
    var changed = 0f
        private set
    var changedFrom = 0
        private set
    var changedTo = 0
        private set

    /** Part of the lines in between that are not what they were, on the sides that are asked for. */
    fun changedIn(from: Int, to: Int, first: Boolean, second: Boolean): Float {
        val lines = maxOf(0, from) until minOf(length, to)
        val different = lines.count { first && now[it * 2] != before[it * 2] || second && now[it * 2 + 1] != before[it * 2 + 1] }
        return if (lines.isEmpty()) 0f else different.toFloat() / lines.count()
    }

    /** The lines that moved in the last step that had any. */
    var movedFrom = 0
        private set
    var movedTo = length
        private set

    /** [index] tells where a sample of a line is in [pixels]. Each half of a line votes, as often only one side moves. */
    inline fun step(pixels: IntArray, samples: Int, index: (line: Int, sample: Int) -> Int): Int {
        val lines = begin()
        val half = samples / 2
        for (line in 0 until size) for (side in 0..1) {
            val start = side * half
            val colour = pixels[index(line, start)] and Pixels.RGB
            var hash = 17L
            var plain = true
            for (s in start until start + half) {
                val c = pixels[index(line, s)] and Pixels.RGB
                if (c != colour) plain = false
                hash = hash * 1_000_003 + c
            }
            // Plain lines look like any other. They only tell whether something has changed
            lines[line * 2 + side] = if (plain) (colour.toLong() shl 1) or PLAIN else (hash shl 2) or side.toLong() shl 1
        }
        return finish()
    }

    @PublishedApi internal val size get() = length
    @PublishedApi internal fun begin(): LongArray { val old = before; before = now; now = old; return now }

    @PublishedApi internal fun finish(): Int {
        if (first) { first = false; changed = 1f; changedFrom = 0; changedTo = length; return 0 }
        var different = 0
        changedFrom = length
        changedTo = 0
        for (i in now.indices) if (now[i] != before[i]) {
            different++
            if (changedFrom == length) changedFrom = i shr 1
            changedTo = (i shr 1) + 1
        }
        changed = different.toFloat() / now.size
        if (different == 0) return 0

        keys.fill(0)
        votes.fill(0)
        for (i in before.indices) {
            val key = before[i]
            if (key and PLAIN != 0L) continue
            val slot = slot(key)
            places[slot] = if (keys[slot] == 0L) i shr 1 else -1 // Lines that repeat say nothing
            keys[slot] = key
        }
        for (i in now.indices) if (now[i] != before[i]) {
            val from = origin(now[i])
            if (from >= 0) votes[(i shr 1) - from + length]++
        }
        var best = 0
        for (s in votes.indices) if (votes[s] > votes[best]) best = s
        if (votes[best] < MIN_VOTES) return 0
        val shift = best - length
        var from = -1
        for (i in now.indices) if (now[i] != before[i] && origin(now[i]) == (i shr 1) - shift) {
            if (from < 0) from = i shr 1
            movedTo = (i shr 1) + 1
        }
        // What scrolls goes on until there is something that stands still. An empty line could be either
        while (from > 0 && !still(from - 1)) from--
        while (movedTo < length && !still(movedTo)) movedTo++
        movedFrom = from
        return shift
    }

    private fun still(line: Int): Boolean {
        val a = line * 2
        return now[a] == before[a] && now[a + 1] == before[a + 1] && (now[a] and PLAIN == 0L || now[a + 1] and PLAIN == 0L)
    }

    private fun origin(key: Long): Int {
        if (key and PLAIN != 0L) return -1
        val slot = slot(key)
        return if (keys[slot] == key) places[slot] else -1
    }

    private fun slot(key: Long): Int {
        var i = ((key xor (key ushr 29)) * -0x61c8864680b583ebL ushr 50).toInt()
        while (keys[i] != 0L && keys[i] != key) i = (i + 1) and (TABLE - 1)
        return i
    }

    companion object {
        const val PLAIN = 1L
        private const val TABLE = 1 shl 14 // More than two for each line of any phone
        private const val MIN_VOTES = 16
    }
}
