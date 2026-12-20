package ca.gibert.podcastplayer.ui.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EInkTest {
    @Test
    fun recognisesEInkMakers() {
        assertTrue(EInk.isEInkDevice("Xteink", "Xteink"))
        assertTrue(EInk.isEInkDevice("ONYX", "BOOX"))
        assertTrue(EInk.isEInkDevice("unknown", "Bigme"))
    }

    @Test
    fun ignoresPhonesAndMissingValues() {
        assertFalse(EInk.isEInkDevice("Google", "google"))
        assertFalse(EInk.isEInkDevice("samsung", "samsung"))
        assertFalse(EInk.isEInkDevice(null, null))
    }
}
