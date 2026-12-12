package ca.gibert.podcastplayer.ui.common

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExternalLinksTest {
    @Test
    fun allowsWebAndMailLinks() {
        assertTrue(ExternalLinks.isAllowed("https://example.com/show"))
        assertTrue(ExternalLinks.isAllowed("HTTP://example.com"))
        assertTrue(ExternalLinks.isAllowed(" https://example.com "))
        assertTrue(ExternalLinks.isAllowed("mailto:host@example.com"))
    }

    @Test
    fun rejectsOtherSchemes() {
        assertFalse(ExternalLinks.isAllowed("intent://scan/#Intent;scheme=zxing;end"))
        assertFalse(ExternalLinks.isAllowed("content://ca.gibert.podcastplayer.files/x"))
        assertFalse(ExternalLinks.isAllowed("file:///data/data/x"))
        assertFalse(ExternalLinks.isAllowed("javascript:alert(1)"))
        assertFalse(ExternalLinks.isAllowed("tel:5551234"))
        assertFalse(ExternalLinks.isAllowed("market://details?id=x"))
        assertFalse(ExternalLinks.isAllowed("example.com/no-scheme"))
        assertFalse(ExternalLinks.isAllowed(""))
    }
}
