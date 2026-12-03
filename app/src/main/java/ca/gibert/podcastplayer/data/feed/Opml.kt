package ca.gibert.podcastplayer.data.feed

import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

data class OpmlEntry(val title: String?, val feedUrl: String)

/**
 * A parsed OPML file. [skipped] holds the raw `xmlUrl` of outlines that were dropped because
 * the URL isn't a usable feed address, so callers can report them instead of losing them.
 */
data class OpmlDocument(val entries: List<OpmlEntry>, val skipped: List<String>)

object Opml {

    /**
     * Returns every outline with an xmlUrl, normalised to http(s) via [FeedUrls] and
     * de-duplicated on the normalised URL, in document order.
     */
    fun parse(input: InputStream, parser: XmlPullParser): OpmlDocument {
        parser.setInput(input, null)
        val out = LinkedHashMap<String, OpmlEntry>()
        val skipped = mutableListOf<String>()
        var sawOpml = false
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name.lowercase()) {
                "opml" -> sawOpml = true
                "outline" -> {
                    val raw = attr(parser, "xmlUrl")?.trim()
                    if (!raw.isNullOrEmpty()) {
                        val url = FeedUrls.normalize(raw)
                        if (url == null) {
                            skipped += raw
                        } else {
                            val title = attr(parser, "title") ?: attr(parser, "text")
                            out.putIfAbsent(url, OpmlEntry(title?.trim(), url))
                        }
                    }
                }
            }
        }
        if (!sawOpml) throw FeedParseException("Not an OPML file")
        return OpmlDocument(out.values.toList(), skipped)
    }

    private fun attr(p: XmlPullParser, name: String): String? {
        for (i in 0 until p.attributeCount) {
            if (p.getAttributeName(i).equals(name, ignoreCase = true)) return p.getAttributeValue(i)
        }
        return null
    }

    fun write(entries: List<OpmlEntry>, dateCreated: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<opml version=\"2.0\">\n")
        append("  <head>\n")
        append("    <title>Podcast Player subscriptions</title>\n")
        append("    <dateCreated>").append(escape(dateCreated)).append("</dateCreated>\n")
        append("  </head>\n")
        append("  <body>\n")
        for (e in entries) {
            val t = escape(e.title ?: e.feedUrl)
            append("    <outline type=\"rss\" text=\"").append(t)
                .append("\" title=\"").append(t)
                .append("\" xmlUrl=\"").append(escape(e.feedUrl)).append("\" />\n")
        }
        append("  </body>\n")
        append("</opml>\n")
    }

    private fun escape(s: String): String = buildString(s.length) {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }
}
