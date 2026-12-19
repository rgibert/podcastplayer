package ca.gibert.podcastplayer.ui.theme

import android.os.Build
import androidx.compose.runtime.staticCompositionLocalOf
import ca.gibert.podcastplayer.data.settings.DisplayMode

/**
 * E Ink mode, for E Ink Android readers such as the Xteink S4.
 *
 * E Ink panels are greyscale, refresh slowly and leave ghosting after animations,
 * so in this mode the app uses a black-and-white theme and skips ripples, colour
 * fades and slide transitions. Everything else behaves the same.
 */
val LocalEInk = staticCompositionLocalOf { false }

object EInk {
    /** Makers of E Ink Android devices, matched against the manufacturer and brand. */
    private val MAKERS = listOf(
        "xteink", "onyx", "boox", "bigme", "meebook", "boyue", "likebook",
        "ratta", "supernote", "mobiscribe", "pocketbook",
    )

    /** Whether a device with this manufacturer and brand has an E Ink screen. */
    fun isEInkDevice(manufacturer: String?, brand: String?): Boolean {
        val names = listOfNotNull(manufacturer, brand).map { it.lowercase() }
        return names.any { name -> MAKERS.any { name.contains(it) } }
    }

    /** Whether this device looks like an E Ink reader. */
    val thisDevice: Boolean by lazy { isEInkDevice(Build.MANUFACTURER, Build.BRAND) }

    /** Whether E Ink mode is on for [mode] on this device. */
    fun enabled(mode: DisplayMode): Boolean = when (mode) {
        DisplayMode.AUTO -> thisDevice
        DisplayMode.STANDARD -> false
        DisplayMode.EINK -> true
    }
}
