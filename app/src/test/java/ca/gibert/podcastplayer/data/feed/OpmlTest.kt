package ca.gibert.podcastplayer.data.feed

import org.kxml2.io.KXmlParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class OpmlTest {
    @Test
    fun parsesNestedOutlinesAndDeduplicates() {
        val xml = """
            <?xml version="1.0"?>
            <opml version="1.0"><head><title>x</title></head><body>
              <outline text="Folder">
                <outline type="rss" text="Show A" xmlUrl="https://a.example/feed"/>
                <outline type="rss" title="Show B" text="B" xmlurl="https://b.example/rss"/>
              </outline>
              <outline type="rss" text="Dup" xmlUrl="https://a.example/feed"/>
              <outline type="rss" text="Not http" xmlUrl="file:///etc/passwd"/>
            </body></opml>
        """.trimIndent()
        val doc = Opml.parse(xml.byteInputStream(), KXmlParser())
        assertEquals(
            listOf(OpmlEntry("Show A", "https://a.example/feed"), OpmlEntry("Show B", "https://b.example/rss")),
            doc.entries,
        )
        assertEquals(listOf("file:///etc/passwd"), doc.skipped)
    }

    @Test
    fun acceptsPodcastSchemesAndBareHosts() {
        val xml = """
            <?xml version="1.0"?>
            <opml version="2.0"><body>
              <outline text="Feed" xmlUrl="feed://c.example/rss"/>
              <outline text="Itpc" xmlUrl="itpc://d.example/rss"/>
              <outline text="Wrapped" xmlUrl="feed:https://e.example/rss"/>
              <outline text="Upper" xmlUrl="HTTPS://f.example/rss"/>
              <outline text="Bare" xmlUrl="g.example/rss"/>
              <outline text="Dup of C" xmlUrl="https://c.example/rss"/>
              <outline text="JS" xmlUrl="javascript:alert(1)"/>
            </body></opml>
        """.trimIndent()
        val doc = Opml.parse(xml.byteInputStream(), KXmlParser())
        assertEquals(
            listOf(
                "https://c.example/rss",
                "https://d.example/rss",
                "https://e.example/rss",
                "https://f.example/rss",
                "https://g.example/rss",
            ),
            doc.entries.map { it.feedUrl },
        )
        assertEquals(listOf("javascript:alert(1)"), doc.skipped)
    }

    @Test
    fun roundTrips() {
        val entries = listOf(OpmlEntry("Tom & Jerry's \"Show\"", "https://x.example/feed?a=1&b=2"))
        val xml = Opml.write(entries, "2026-12-01T00:00:00Z")
        assertEquals(entries, Opml.parse(xml.byteInputStream(), KXmlParser()).entries)
    }

    @Test
    fun rejectsNonOpml() {
        assertFailsWith<FeedParseException> { Opml.parse("<rss/>".byteInputStream(), KXmlParser()) }
    }
}
