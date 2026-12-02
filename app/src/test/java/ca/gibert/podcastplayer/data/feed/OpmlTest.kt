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
        val entries = Opml.parse(xml.byteInputStream(), KXmlParser())
        assertEquals(
            listOf(OpmlEntry("Show A", "https://a.example/feed"), OpmlEntry("Show B", "https://b.example/rss")),
            entries,
        )
    }

    @Test
    fun roundTrips() {
        val entries = listOf(OpmlEntry("Tom & Jerry's \"Show\"", "https://x.example/feed?a=1&b=2"))
        val xml = Opml.write(entries, "2026-12-01T00:00:00Z")
        assertEquals(entries, Opml.parse(xml.byteInputStream(), KXmlParser()))
    }

    @Test
    fun rejectsNonOpml() {
        assertFailsWith<FeedParseException> { Opml.parse("<rss/>".byteInputStream(), KXmlParser()) }
    }
}
