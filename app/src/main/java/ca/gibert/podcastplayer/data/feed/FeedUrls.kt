package ca.gibert.podcastplayer.data.feed

/** Normalises the feed URL forms found in the wild (OPML exports, pasted links) to http(s). */
object FeedUrls {

    /** Pseudo-schemes podcast apps use for "subscribe to this feed"; they all mean https. */
    private val PODCAST_SCHEMES = setOf("feed", "itpc", "pcast", "podcast")

    private val SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):(.*)$", RegexOption.DOT_MATCHES_ALL)
    private val HOST_PORT = Regex("^[^/:]+:\\d+(/.*)?$", RegexOption.DOT_MATCHES_ALL)

    /**
     * Returns an http(s) URL, or null if [raw] is blank or uses a scheme that isn't a feed
     * (file:, javascript:, mailto:, …).
     *
     * - `http://` / `https://` (any case) → scheme lower-cased, rest unchanged
     * - `feed://x`, `itpc://x`, `pcast://x`, `podcast://x` → `https://x`
     * - `feed:https://x` → `https://x`
     * - `example.com/feed`, `example.com:8080/feed` → `https://…`
     */
    fun normalize(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        if (HOST_PORT.matches(s)) return "https://$s"
        val m = SCHEME.matchEntire(s) ?: return "https://$s"
        val scheme = m.groupValues[1].lowercase()
        val rest = m.groupValues[2]
        return when (scheme) {
            "http", "https" -> if (rest.startsWith("//") && rest.length > 2) "$scheme:$rest" else null
            in PODCAST_SCHEMES -> when {
                rest.startsWith("//") -> normalizeNested(rest.substring(2))
                else -> normalizeNested(rest)
            }
            else -> null
        }
    }

    /** `feed:https://x` and `feed://https://x` wrap a full URL; `feed://x` wraps a bare host. */
    private fun normalizeNested(inner: String): String? {
        if (inner.isEmpty()) return null
        val nested = SCHEME.matchEntire(inner)?.groupValues?.get(1)?.lowercase()
        return when {
            nested == "http" || nested == "https" -> normalize(inner)
            nested != null && !HOST_PORT.matches(inner) -> null
            else -> "https://$inner"
        }
    }
}
