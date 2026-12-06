package ca.gibert.podcastplayer.data.repo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoArchiveTest {
    @Test
    fun blankOrInvalidPatternsTurnTheRuleOff() {
        assertNull(AutoArchive.compile(null))
        assertNull(AutoArchive.compile(""))
        assertNull(AutoArchive.compile("   "))
        assertNull(AutoArchive.compile("(unclosed"))
        assertFalse(AutoArchive.matches(null, "Anything"))
    }

    @Test
    fun matchesAnywhereInTheTitleIgnoringCase() {
        val rule = AutoArchive.compile("trailer|bonus")
        assertTrue(AutoArchive.matches(rule, "Season 3 TRAILER"))
        assertTrue(AutoArchive.matches(rule, "Bonus: Q&A"))
        assertFalse(AutoArchive.matches(rule, "Episode 12: The Return"))
    }

    @Test
    fun anchorsAndInlineFlagsWork() {
        val anchored = AutoArchive.compile("^rerun")
        assertTrue(AutoArchive.matches(anchored, "Rerun: Episode 1"))
        assertFalse(AutoArchive.matches(anchored, "Not a rerun"))

        val caseSensitive = AutoArchive.compile("(?-i)AD")
        assertTrue(AutoArchive.matches(caseSensitive, "AD break"))
        assertFalse(AutoArchive.matches(caseSensitive, "Ad break"))
    }

    @Test
    fun reportsSyntaxErrors() {
        assertNull(AutoArchive.error(""))
        assertNull(AutoArchive.error("a+b"))
        assertNotNull(AutoArchive.error("[abc"))
        assertNotNull(AutoArchive.error("*oops"))
    }

    @Test
    fun plainWordsAreLiteralEnough() {
        assertEquals(true, AutoArchive.matches(AutoArchive.compile("Patreon"), "Patreon preview"))
    }
}
