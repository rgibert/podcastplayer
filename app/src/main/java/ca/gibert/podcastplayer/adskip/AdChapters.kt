package ca.gibert.podcastplayer.adskip

/** A chapter from the feed's chapters file or the audio file's ID3 tags. Times in ms. */
data class Chapter(val startMs: Long, val endMs: Long?, val title: String?)

/** A stretch of an episode to skip, in ms. [endMs] is exclusive. */
data class TimeRange(val startMs: Long, val endMs: Long, val label: String? = null) {
    val lengthMs: Long get() = endMs - startMs
}

/**
 * Finds ad breaks in an episode's chapters. Many shows that publish chapters
 * mark their ad breaks with a chapter titled "Ad", "Sponsor", "Ad break" and so on.
 */
object AdChapters {

    // Whole words only, so "Adam", "Address" or "Shadow" never count. "Ad-free" isn't an ad.
    private val adTitle = Regex(
        """\b(ads?(?!-free)|adverts?|advertisements?|advertising|sponsors?|sponsored|sponsorships?|""" +
            """commercials?|commercial break|promos?|promotion|mid-?rolls?|pre-?rolls?|post-?rolls?|""" +
            """brought to you by|word from our sponsors?)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Shortest and longest chapter we accept as an ad: rules out mislabelled chapters. */
    const val MIN_AD_MS = 5_000L
    const val MAX_AD_MS = 15 * 60_000L

    fun isAdTitle(title: String?): Boolean = title != null && adTitle.containsMatchIn(title)

    /**
     * The ad chapters as ranges. A chapter without an end runs to the next chapter's start,
     * or to [durationMs]; if neither is known it is left out.
     */
    fun adRanges(chapters: List<Chapter>, durationMs: Long?): List<TimeRange> {
        val sorted = chapters.filter { it.startMs >= 0 }.sortedBy { it.startMs }
        return sorted.mapIndexedNotNull { i, ch ->
            if (!isAdTitle(ch.title)) return@mapIndexedNotNull null
            val end = ch.endMs?.takeIf { it > ch.startMs }
                ?: sorted.getOrNull(i + 1)?.startMs
                ?: durationMs
                ?: return@mapIndexedNotNull null
            TimeRange(ch.startMs, end, ch.title?.trim())
                .takeIf { it.lengthMs in MIN_AD_MS..MAX_AD_MS }
        }
    }
}
