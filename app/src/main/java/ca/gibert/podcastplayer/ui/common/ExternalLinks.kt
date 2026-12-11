package ca.gibert.podcastplayer.ui.common

/**
 * Links that come from podcast feeds (show-note hrefs, a podcast's website) are untrusted.
 * Only these schemes are handed to other apps, so a feed can't make a tap fire `intent:`,
 * `content:`, `file:`, `tel:` or another app's custom deep link.
 */
object ExternalLinks {
    private val allowedSchemes = setOf("http", "https", "mailto")

    fun isAllowed(url: String): Boolean {
        val trimmed = url.trim()
        val colon = trimmed.indexOf(':')
        if (colon <= 0) return false
        val scheme = trimmed.substring(0, colon).lowercase()
        return scheme in allowedSchemes
    }
}
