package ca.gibert.podcastplayer.youtube

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.kxml2.io.KXmlParser
import kotlin.test.Test
import kotlin.test.assertEquals

class YouTubeChannelFeedTest {
    private val xml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns:media="http://search.yahoo.com/mrss/" xmlns="http://www.w3.org/2005/Atom">
         <link rel="self" href="http://www.youtube.com/feeds/videos.xml?channel_id=UCaaaaaaaaaaaaaaaaaaaaaa"/>
         <id>yt:channel:aaaaaaaaaaaaaaaaaaaaaa</id>
         <yt:channelId>aaaaaaaaaaaaaaaaaaaaaa</yt:channelId>
         <title>The Science Show</title>
         <published>2015-01-01T00:00:00+00:00</published>
         <entry>
          <id>yt:video:dQw4w9WgXcQ</id>
          <yt:videoId>dQw4w9WgXcQ</yt:videoId>
          <title>Episode 12: Volcanoes</title>
          <published>2026-11-30T15:00:05+00:00</published>
          <updated>2026-12-01T00:00:00+00:00</updated>
          <media:group><media:title>Media title, ignored</media:title></media:group>
         </entry>
         <entry>
          <yt:videoId>bad</yt:videoId>
          <title>Broken id</title>
          <published>2026-11-29T15:00:00+00:00</published>
         </entry>
        </feed>
    """.trimIndent()

    @Test
    fun parsesTitleAndVideos() {
        val feed = YouTubeChannelFeed.parse(xml.byteInputStream(), KXmlParser())
        assertEquals("The Science Show", feed.title)
        assertEquals(
            listOf(YouTubeVideo("dQw4w9WgXcQ", "Episode 12: Volcanoes", 1_796_050_805_000L)),
            feed.videos,
        )
    }

    @Test
    fun fetchesByChannelId() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody(xml))
        server.start()
        val feed = YouTubeChannelFeed(OkHttpClient(), { KXmlParser() }, server.url("/feeds/videos.xml"))
            .latest("UCaaaaaaaaaaaaaaaaaaaaaa")
        assertEquals(1, feed.videos.size)
        assertEquals("UCaaaaaaaaaaaaaaaaaaaaaa", server.takeRequest().requestUrl?.queryParameter("channel_id"))
        server.shutdown()
    }
}
