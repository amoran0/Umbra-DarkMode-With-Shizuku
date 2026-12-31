package com.home.umbra

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrontRulesTest {
    @Test fun watchesTheFrontAppOnlyWhenNeeded() {
        assertFalse(FrontRules().needsWatcher)
        assertFalse(FrontRules(legacy = true).needsWatcher)
        assertFalse(FrontRules(leave = setOf("a")).needsWatcher)
        assertTrue(FrontRules(legacy = true, leave = setOf("a")).needsWatcher)
        assertTrue(FrontRules(chosen = setOf("a")).needsWatcher)
        assertTrue(FrontRules(watch = setOf("a")).needsWatcher)
    }

    @Test fun neverTouchesAppsWithTheirOwnDarkMode() {
        val rules = FrontRules(legacy = true, leave = setOf("own"), light = setOf("own"), watch = setOf("own"))
        assertEquals(Front(forceDark = false, layer = Layer.NONE), rules.forApp("own"))
    }

    @Test fun oneAppNeverGetsBothEffects() {
        val rules = FrontRules(legacy = true, chosen = setOf("chosen"), light = setOf("light"), watch = setOf("watch"))
        assertEquals(Front(forceDark = true, layer = Layer.NONE), rules.forApp("other"))
        assertEquals(Front(forceDark = true, layer = Layer.WATCH), rules.forApp("watch"))
        assertEquals(Front(forceDark = false, layer = Layer.KNOWN), rules.forApp("light"))
        assertEquals(Front(forceDark = false, layer = Layer.CHOSEN), rules.forApp("chosen"))
    }

    @Test fun coversOnlyTheStartOfWhatTheSystemDarkens() {
        val rules = FrontRules(start = setOf("start", "own"), leave = setOf("own"))
        assertTrue(rules.needsWatcher)
        assertEquals(Front(forceDark = false, layer = Layer.START), rules.forApp("start"))
        assertEquals(Layer.NONE, rules.forApp("own").layer)
    }

    @Test fun leavesAppsAloneWhereOnlyTheSystemKnows() {
        val rules = FrontRules(unsure = setOf("a"))
        assertTrue(rules.needsWatcher)
        assertEquals(Front(forceDark = false, layer = Layer.NONE), rules.forApp("a"))
    }

    @Test fun theUsersChoiceComesFirst() {
        val rules = FrontRules(legacy = true, leave = setOf("a"), chosen = setOf("a"))
        assertEquals(Layer.CHOSEN, rules.forApp("a").layer)
    }

    @Test fun offersOnlyWhatEachVersionCanDo() {
        assertEquals(listOf(Mode.AUTO, Mode.INVERT), Mode.availableOn(Backend.INVERT_ONLY))
        assertFalse(Mode.ALWAYS in Mode.availableOn(Backend.LEGACY))
        assertEquals(Mode.entries.toList(), Mode.availableOn(Backend.PER_APP))
    }
}
