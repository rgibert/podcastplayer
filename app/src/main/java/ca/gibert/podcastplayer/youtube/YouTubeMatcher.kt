package ca.gibert.podcastplayer.youtube

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** An episode that could be matched to a video. */
data class EpisodeToMatch(val id: Long, val title: String, val pubDate: Long)

/**
 * Matches a channel's videos to a podcast's episodes by title and publish date.
 *
 * Shows rarely use the same title on both: YouTube titles add the show's name, guests, or emoji,
 * and drop or add the episode number. So titles are compared as sets of words, and a title that
 * contains most of the other's words counts as close. The publish dates must be within
 * [MAX_DAYS] of each other (videos often go up a day or two after the audio), and the closer
 * they are the better. Numbers matter: "Weekly news 123" and "Weekly news 124" don't match.
 * Each video goes to at most one episode and each episode gets at most one video, best pairs first.
 */
object YouTubeMatcher {
    const val MAX_DAYS = 10
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** Below this title similarity, a pair is never a match. */
    private const val MIN_SIMILARITY = 0.6

    /** Score lost per day between the two publish dates. */
    private const val DAY_PENALTY = 0.02

    /** Words that say nothing about which episode it is. */
    private val filler = setOf(
        "the", "a", "an", "and", "of", "with", "ep", "episode", "podcast", "full", "video", "audio", "official",
        "pt", "part", "feat", "ft", "w",
    )

    /**
     * Episode id to video id for each match. [taken] are videos already linked to another episode
     * of this podcast; they're skipped.
     */
    fun match(episodes: List<EpisodeToMatch>, videos: List<YouTubeVideo>, taken: Set<String> = emptySet()): Map<Long, String> {
        val available = videos.filter { it.id !in taken }.distinctBy { it.id }
        if (episodes.isEmpty() || available.isEmpty()) return emptyMap()
        val videoTitles = available.associate { it.id to Title.of(it.title) }

        data class Pair(val episode: Long, val video: String, val score: Double)
        val pairs = mutableListOf<Pair>()
        for (e in episodes) {
            val et = Title.of(e.title)
            if (et.words.isEmpty()) continue
            for (v in available) {
                val days = abs(v.publishedAt - e.pubDate).toDouble() / DAY_MS
                if (days > MAX_DAYS) continue
                val sim = similarity(et, videoTitles.getValue(v.id))
                if (sim < MIN_SIMILARITY) continue
                pairs += Pair(e.id, v.id, sim - DAY_PENALTY * days)
            }
        }

        val result = HashMap<Long, String>()
        val usedVideos = HashSet<String>()
        for (p in pairs.sortedByDescending { it.score }) {
            if (p.episode in result || p.video in usedVideos) continue
            result[p.episode] = p.video
            usedVideos += p.video
        }
        return result
    }

    /** 0..1: how alike two titles are. */
    internal fun similarity(a: Title, b: Title): Double {
        if (a.words.isEmpty() || b.words.isEmpty()) return 0.0
        // Different numbers (episode 123 vs 124, part 1 vs 2) mean different episodes.
        if (a.numbers.isNotEmpty() && b.numbers.isNotEmpty() && a.numbers.intersect(b.numbers).isEmpty()) return 0.0
        val common = a.words.intersect(b.words).size.toDouble()
        val jaccard = common / a.words.union(b.words).size
        val smaller = min(a.words.size, b.words.size)
        // One title holding most of the other's words: the other added the show's name or guests.
        // Only for titles of a few words, so "Q&A" doesn't match every title with "q" and "a".
        val overlap = if (smaller >= 3) common / smaller * 0.95 else 0.0
        return max(jaccard, overlap)
    }

    internal class Title private constructor(val words: Set<String>, val numbers: Set<String>) {
        companion object {
            private val marks = Regex("\\p{M}+")
            private val nonWord = Regex("[^\\p{L}\\p{N}]+")
            private val digits = Regex("^\\d+$")

            fun of(raw: String): Title {
                val plain = marks.replace(Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD), "")
                val tokens = plain.split(nonWord).filter { it.isNotEmpty() }
                    // "007" and "7" are the same episode number.
                    .map { if (digits.matches(it)) it.trimStart('0').ifEmpty { "0" } else it }
                val words = tokens.filter { it !in filler }.toSet()
                return Title(words, words.filter { digits.matches(it) }.toSet())
            }
        }
    }
}
