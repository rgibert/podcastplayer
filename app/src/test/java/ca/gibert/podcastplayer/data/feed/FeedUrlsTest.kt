package ca.gibert.podcastplayer.data.feed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FeedUrlsTest {
    @Test
    fun keepsHttpAndHttps() {
        assertEquals("https://a.example/feed?x=1", FeedUrls.normalize("  https://a.example/feed?x=1 "))
        assertEquals("http://a.example/feed", FeedUrls.normalize("http://a.example/feed"))
        assertEquals("https://a.example/Feed", FeedUrls.normalize("HTTPS://a.example/Feed"))
    }

    @Test
    fun mapsPodcastSchemesToHttps() {
        assertEquals("https://a.example/rss", FeedUrls.normalize("feed://a.example/rss"))
        assertEquals("https://a.example/rss", FeedUrls.normalize("itpc://a.example/rss"))
        assertEquals("https://a.example/rss", FeedUrls.normalize("pcast://a.example/rss"))
        assertEquals("https://a.example/rss", FeedUrls.normalize("podcast://a.example/rss"))
        assertEquals("http://a.example/rss", FeedUrls.normalize("feed:http://a.example/rss"))
        assertEquals("https://a.example/rss", FeedUrls.normalize("feed://https://a.example/rss"))
    }

    @Test
    fun addsSchemeToBareHosts() {
        assertEquals("https://a.example/rss", FeedUrls.normalize("a.example/rss"))
        assertEquals("https://a.example:8080/rss", FeedUrls.normalize("a.example:8080/rss"))
        assertEquals("https://localhost:8080", FeedUrls.normalize("localhost:8080"))
    }

    @Test
    fun rejectsNonFeeds() {
        assertNull(FeedUrls.normalize(null))
        assertNull(FeedUrls.normalize("   "))
        assertNull(FeedUrls.normalize("file:///etc/passwd"))
        assertNull(FeedUrls.normalize("javascript:alert(1)"))
        assertNull(FeedUrls.normalize("mailto:a@example.com"))
        assertNull(FeedUrls.normalize("https:"))
        assertNull(FeedUrls.normalize("feed://"))
        assertNull(FeedUrls.normalize("feed:file:///etc/passwd"))
    }
}
