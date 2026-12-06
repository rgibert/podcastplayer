package ca.gibert.podcastplayer.data.feed

import org.kxml2.io.KXmlParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RssParserTest {
    private val parser = RssParser { KXmlParser() }

    private fun parse(xml: String) = parser.parse(xml.byteInputStream(), "UTF-8")

    private val sample = """
        <?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0"
             xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"
             xmlns:content="http://purl.org/rss/1.0/modules/content/">
          <channel>
            <title>Test &amp; Show</title>
            <link>https://example.com</link>
            <description>Plain description</description>
            <itunes:author>Jane Host</itunes:author>
            <itunes:image href="https://example.com/art.jpg"/>
            <image><url>https://example.com/rss-art.jpg</url><title>ignored</title></image>
            <item>
              <title>Episode 2</title>
              <guid isPermaLink="false">ep-2</guid>
              <pubDate>Tue, 01 Dec 2026 10:00:00 +0000</pubDate>
              <description>Short</description>
              <content:encoded><![CDATA[<p>Full <b>notes</b> 12:34</p>]]></content:encoded>
              <itunes:duration>1:02:03</itunes:duration>
              <itunes:image href="https://example.com/ep2.jpg"/>
              <enclosure url="https://cdn.example.com/ep2.mp3" length="12345" type="audio/mpeg"/>
            </item>
            <item>
              <title>Episode 1</title>
              <pubDate>Mon, 30 Nov 2026 10:00:00 GMT</pubDate>
              <itunes:duration>2700</itunes:duration>
              <enclosure url="https://cdn.example.com/ep1.mp3" type="audio/mpeg"/>
            </item>
            <item>
              <title>No audio</title>
              <guid>text-only</guid>
            </item>
          </channel>
        </rss>
    """.trimIndent()

    @Test
    fun parsesChannel() {
        val feed = parse(sample)
        assertEquals("Test & Show", feed.title)
        assertEquals("Jane Host", feed.author)
        assertEquals("Plain description", feed.description)
        assertEquals("https://example.com/art.jpg", feed.artworkUrl)
        assertEquals("https://example.com", feed.website)
    }

    @Test
    fun parsesEpisodesAndSkipsItemsWithoutEnclosure() {
        val eps = parse(sample).episodes
        assertEquals(2, eps.size)
        val e2 = eps[0]
        assertEquals("ep-2", e2.guid)
        assertEquals("Episode 2", e2.title)
        assertEquals("<p>Full <b>notes</b> 12:34</p>", e2.description)
        assertEquals(3723L, e2.durationSec)
        assertEquals(12345L, e2.enclosureLength)
        assertEquals("audio/mpeg", e2.enclosureType)
        assertEquals("https://example.com/ep2.jpg", e2.imageUrl)
        assertEquals(1796119200000L, e2.pubDate)
    }

    @Test
    fun guidFallsBackToEnclosureUrl() {
        val e1 = parse(sample).episodes[1]
        assertEquals("https://cdn.example.com/ep1.mp3", e1.guid)
        assertEquals(2700L, e1.durationSec)
        assertNull(e1.enclosureLength)
        assertNull(e1.description)
    }

    @Test
    fun rssImageUsedWhenNoItunesImage() {
        val xml = """<rss><channel><title>T</title><image><url>https://x/a.png</url></image></channel></rss>"""
        assertEquals("https://x/a.png", parse(xml).artworkUrl)
    }

    @Test
    fun rejectsNonRss() {
        assertFailsWith<FeedParseException> { parse("<html><body>nope</body></html>") }
    }

    @Test
    fun rejectsMissingTitle() {
        assertFailsWith<FeedParseException> { parse("<rss><channel></channel></rss>") }
    }

    @Test
    fun itemTitleDoesNotOverrideChannelTitle() {
        val xml = """<rss><channel><item><title>Item</title><enclosure url="https://x/1.mp3"/></item><title>Channel</title></channel></rss>"""
        val feed = parse(xml)
        assertEquals("Channel", feed.title)
        assertTrue(feed.episodes.single().title == "Item")
    }

    @Test
    fun readsEpisodeAndSeasonNumbers() {
        val xml = """
            <rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"
                 xmlns:podcast="https://podcastindex.org/namespace/1.0">
              <channel><title>T</title>
                <item><guid>a</guid><itunes:episode>14</itunes:episode><itunes:season>2</itunes:season>
                  <podcast:episode>99</podcast:episode><enclosure url="https://x/a.mp3"/></item>
                <item><guid>b</guid><podcast:episode>7</podcast:episode><enclosure url="https://x/b.mp3"/></item>
                <item><guid>c</guid><podcast:episode>7.5</podcast:episode><itunes:episode> nope </itunes:episode>
                  <enclosure url="https://x/c.mp3"/></item>
                <item><guid>d</guid><enclosure url="https://x/d.mp3"/></item>
              </channel>
            </rss>
        """.trimIndent()
        val (a, b, c, d) = parse(xml).episodes
        assertEquals(14, a.episodeNumber)
        assertEquals(2, a.seasonNumber)
        assertEquals(7, b.episodeNumber)
        assertNull(b.seasonNumber)
        assertNull(c.episodeNumber)
        assertNull(d.episodeNumber)
    }

    @Test
    fun episodeLabel() {
        assertEquals("S2 E14", EpisodeNumbers.label(14, 2))
        assertEquals("E14", EpisodeNumbers.label(14, null))
        assertNull(EpisodeNumbers.label(null, 2))
    }

    @Test
    fun `reads the Podcasting 2_0 chapters url`() {
        val feed = parse(
            """
            <rss version="2.0" xmlns:podcast="https://podcastindex.org/namespace/1.0">
              <channel>
                <title>Chapters</title>
                <item>
                  <guid>a</guid>
                  <enclosure url="https://cdn.example.com/a.mp3" type="audio/mpeg"/>
                  <podcast:chapters url="https://example.com/a.json" type="application/json+chapters"/>
                </item>
                <item>
                  <guid>b</guid>
                  <enclosure url="https://cdn.example.com/b.mp3" type="audio/mpeg"/>
                </item>
              </channel>
            </rss>
            """.trimIndent(),
        )
        assertEquals("https://example.com/a.json", feed.episodes[0].chaptersUrl)
        assertNull(feed.episodes[1].chaptersUrl)
    }

    @Test
    fun readsItemLinksAndIgnoresNonWebOnes() {
        val feed = parse(
            """
            <rss version="2.0"><channel><title>T</title><link>https://show.example</link>
              <item><title>A</title><link> https://www.youtube.com/watch?v=dQw4w9WgXcQ </link>
                <enclosure url="https://cdn.example.com/a.mp3"/></item>
              <item><title>B</title><link>mailto:host@example.com</link>
                <enclosure url="https://cdn.example.com/b.mp3"/></item>
              <item><title>C</title><enclosure url="https://cdn.example.com/c.mp3"/></item>
            </channel></rss>
            """.trimIndent(),
        )
        assertEquals("https://show.example", feed.website)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", feed.episodes[0].link)
        assertNull(feed.episodes[1].link)
        assertNull(feed.episodes[2].link)
    }
}
