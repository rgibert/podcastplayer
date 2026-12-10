package ca.gibert.podcastplayer.data.repo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoMarkPlayedTest {
    @Test
    fun blankOrInvalidPatternsTurnTheRuleOff() {
        assertNull(AutoMarkPlayed.compile(null))
        assertNull(AutoMarkPlayed.compile(""))
        assertNull(AutoMarkPlayed.compile("   "))
        assertNull(AutoMarkPlayed.compile("(unclosed"))
        assertFalse(AutoMarkPlayed.matches(null, "Anything"))
    }

    @Test
    fun matchesAnywhereInTheTitleIgnoringCase() {
        val rule = AutoMarkPlayed.compile("trailer|bonus")
        assertTrue(AutoMarkPlayed.matches(rule, "Season 3 TRAILER"))
        assertTrue(AutoMarkPlayed.matches(rule, "Bonus: Q&A"))
        assertFalse(AutoMarkPlayed.matches(rule, "Episode 12: The Return"))
    }

    @Test
    fun anchorsAndInlineFlagsWork() {
        val anchored = AutoMarkPlayed.compile("^rerun")
        assertTrue(AutoMarkPlayed.matches(anchored, "Rerun: Episode 1"))
        assertFalse(AutoMarkPlayed.matches(anchored, "Not a rerun"))

        val caseSensitive = AutoMarkPlayed.compile("(?-i)AD")
        assertTrue(AutoMarkPlayed.matches(caseSensitive, "AD break"))
        assertFalse(AutoMarkPlayed.matches(caseSensitive, "Ad break"))
    }

    @Test
    fun reportsSyntaxErrors() {
        assertNull(AutoMarkPlayed.error(""))
        assertNull(AutoMarkPlayed.error("a+b"))
        assertNotNull(AutoMarkPlayed.error("[abc"))
        assertNotNull(AutoMarkPlayed.error("*oops"))
    }

    @Test
    fun plainWordsAreLiteralEnough() {
        assertEquals(true, AutoMarkPlayed.matches(AutoMarkPlayed.compile("Patreon"), "Patreon preview"))
    }
}
