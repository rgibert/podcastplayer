package ca.gibert.podcastplayer.data.feed

import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

data class ParsedFeed(
    val title: String,
    val author: String?,
    val description: String?,
    val artworkUrl: String?,
    val website: String?,
    val episodes: List<ParsedEpisode>,
)

data class ParsedEpisode(
    val guid: String,
    val title: String,
    val description: String?,
    val pubDate: Long?,
    val durationSec: Long?,
    val enclosureUrl: String,
    val enclosureType: String?,
    val enclosureLength: Long?,
    val imageUrl: String?,
    val episodeNumber: Int? = null,
    val seasonNumber: Int? = null,
    /** Podcasting 2.0 `<podcast:chapters>` JSON file, if the episode has one. */
    val chaptersUrl: String? = null,
    /** The item's `<link>`, when it's an http(s) URL. */
    val link: String? = null,
)

class FeedParseException(message: String) : Exception(message)

/**
 * Streaming RSS 2.0 podcast feed parser. Takes a namespace-aware [XmlPullParser]
 * so it runs against the platform parser on device and kxml2 in unit tests.
 */
class RssParser(private val newParser: () -> XmlPullParser) {

    fun parse(input: InputStream, charset: String? = null): ParsedFeed {
        val parser = newParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(input, charset)
        return parse(parser)
    }

    private fun parse(p: XmlPullParser): ParsedFeed {
        var title: String? = null
        var author: String? = null
        var description: String? = null
        var itunesSummary: String? = null
        var itunesImage: String? = null
        var rssImage: String? = null
        var link: String? = null
        val episodes = mutableListOf<ParsedEpisode>()
        var sawRss = false

        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType != XmlPullParser.START_TAG) continue
            val ns = p.namespace.orEmpty()
            when {
                p.name == "rss" && ns.isEmpty() -> sawRss = true
                p.name == "channel" && ns.isEmpty() -> Unit
                p.name == "item" && ns.isEmpty() -> parseItem(p)?.let(episodes::add)
                p.depth != 3 -> Unit // only direct children of <channel> below
                ns.isEmpty() && p.name == "title" -> title = readText(p)
                ns.isEmpty() && p.name == "description" -> description = readText(p)
                ns.isEmpty() && p.name == "link" -> link = readText(p)
                ns.isEmpty() && p.name == "image" -> rssImage = readRssImageUrl(p)
                ns == ITUNES && p.name == "author" -> author = readText(p)
                ns == ITUNES && p.name == "summary" -> itunesSummary = readText(p)
                ns == ITUNES && p.name == "image" -> itunesImage = p.getAttributeValue(null, "href")
            }
        }

        if (!sawRss) throw FeedParseException("Not an RSS feed")
        return ParsedFeed(
            title = title?.takeIf { it.isNotBlank() } ?: throw FeedParseException("Feed has no title"),
            author = author?.takeIf { it.isNotBlank() },
            description = (description ?: itunesSummary)?.takeIf { it.isNotBlank() },
            artworkUrl = (itunesImage ?: rssImage)?.takeIf { it.isNotBlank() },
            website = link?.takeIf { it.isNotBlank() },
            episodes = episodes,
        )
    }

    private fun parseItem(p: XmlPullParser): ParsedEpisode? {
        val itemDepth = p.depth
        var guid: String? = null
        var title: String? = null
        var description: String? = null
        var contentEncoded: String? = null
        var itunesSummary: String? = null
        var pubDate: Long? = null
        var duration: Long? = null
        var url: String? = null
        var type: String? = null
        var length: Long? = null
        var image: String? = null
        var itunesEpisode: Int? = null
        var itunesSeason: Int? = null
        var podcastEpisode: Int? = null
        var podcastSeason: Int? = null
        var chapters: String? = null
        var link: String? = null

        while (!(p.next() == XmlPullParser.END_TAG && p.depth == itemDepth)) {
            if (p.eventType == XmlPullParser.END_DOCUMENT) break
            if (p.eventType != XmlPullParser.START_TAG || p.depth != itemDepth + 1) continue
            val ns = p.namespace.orEmpty()
            when {
                ns.isEmpty() && p.name == "guid" -> guid = readText(p)
                ns.isEmpty() && p.name == "title" -> title = readText(p)
                ns.isEmpty() && p.name == "description" -> description = readText(p)
                ns.isEmpty() && p.name == "pubDate" -> pubDate = FeedDates.parse(readText(p))
                ns.isEmpty() && p.name == "link" -> link = readText(p)
                ns.isEmpty() && p.name == "enclosure" -> {
                    url = p.getAttributeValue(null, "url")?.trim()
                    type = p.getAttributeValue(null, "type")?.trim()
                    length = p.getAttributeValue(null, "length")?.trim()?.toLongOrNull()?.takeIf { it > 0 }
                }
                ns == CONTENT && p.name == "encoded" -> contentEncoded = readText(p)
                ns == ITUNES && p.name == "summary" -> itunesSummary = readText(p)
                ns == ITUNES && p.name == "duration" -> duration = Durations.parse(readText(p))
                ns == ITUNES && p.name == "image" -> image = p.getAttributeValue(null, "href")
                ns == ITUNES && p.name == "episode" -> itunesEpisode = readNumber(readText(p))
                ns == ITUNES && p.name == "season" -> itunesSeason = readNumber(readText(p))
                ns == PODCAST && p.name == "episode" -> podcastEpisode = readNumber(readText(p))
                ns == PODCAST && p.name == "season" -> podcastSeason = readNumber(readText(p))
                (ns == PODCAST || ns == PODCAST_GITHUB) && p.name == "chapters" -> {
                    val type = p.getAttributeValue(null, "type")?.trim()?.lowercase()
                    if (type == null || "json" in type) chapters = p.getAttributeValue(null, "url")
                }
            }
        }

        val enclosure = url?.takeIf { it.isNotBlank() } ?: return null
        return ParsedEpisode(
            guid = guid?.trim()?.takeIf { it.isNotEmpty() } ?: enclosure,
            title = title?.trim()?.takeIf { it.isNotEmpty() } ?: "Untitled episode",
            description = (contentEncoded ?: description ?: itunesSummary)?.trim()?.takeIf { it.isNotEmpty() },
            pubDate = pubDate,
            durationSec = duration,
            enclosureUrl = enclosure,
            enclosureType = type,
            enclosureLength = length,
            imageUrl = image?.trim()?.takeIf { it.isNotEmpty() },
            episodeNumber = itunesEpisode ?: podcastEpisode,
            seasonNumber = itunesSeason ?: podcastSeason,
            chaptersUrl = chapters?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") },
            link = link?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") },
        )
    }

    private fun readRssImageUrl(p: XmlPullParser): String? {
        val depth = p.depth
        var url: String? = null
        while (!(p.next() == XmlPullParser.END_TAG && p.depth == depth)) {
            if (p.eventType == XmlPullParser.END_DOCUMENT) break
            if (p.eventType == XmlPullParser.START_TAG && p.name == "url" && p.namespace.isNullOrEmpty()) {
                url = readText(p)
            }
        }
        return url
    }

    /** A positive whole number, e.g. `14` or `14.0`; anything else (`14.5`, `0`, `two`) is null. */
    private fun readNumber(raw: String): Int? =
        raw.toBigDecimalOrNull()
            ?.takeIf { it.signum() > 0 && it.stripTrailingZeros().scale() <= 0 }
            ?.let { runCatching { it.intValueExact() }.getOrNull() }

    /** Reads the text content of the current element (including CDATA), skipping nested tags. */
    private fun readText(p: XmlPullParser): String {
        val depth = p.depth
        val sb = StringBuilder()
        while (true) {
            when (p.next()) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> sb.append(p.text)
                XmlPullParser.END_TAG -> if (p.depth == depth) break
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        return sb.toString().trim()
    }

    companion object {
        const val ITUNES = "http://www.itunes.com/dtds/podcast-1.0.dtd"
        const val CONTENT = "http://purl.org/rss/1.0/modules/content/"

        /** Podcasting 2.0 namespace. Some feeds use the GitHub URL; both are accepted. */
        const val PODCAST = "https://podcastindex.org/namespace/1.0"
        const val PODCAST_GITHUB = "https://github.com/Podcastindex-org/podcast-namespace/blob/main/docs/1.0.md"
    }
}
