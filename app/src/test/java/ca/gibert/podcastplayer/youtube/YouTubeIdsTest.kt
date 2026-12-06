package ca.gibert.podcastplayer.youtube

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class YouTubeIdsTest {
    private val id = "dQw4w9WgXcQ"
    private val channel = "UC" + "a".repeat(22)

    @Test
    fun readsVideoIdsFromEveryLinkShape() {
        listOf(
            id,
            "https://www.youtube.com/watch?v=$id",
            "https://youtube.com/watch?feature=share&v=$id&t=42s",
            "http://m.youtube.com/watch?v=$id",
            "https://music.youtube.com/watch?v=$id&list=RD",
            "youtube.com/watch?v=$id",
            "https://youtu.be/$id",
            "https://youtu.be/$id?si=abc&t=10",
            "https://www.youtube.com/shorts/$id",
            "https://www.youtube.com/live/$id?feature=share",
            "https://www.youtube.com/embed/$id",
            "https://www.youtube-nocookie.com/embed/$id",
            "  https://youtu.be/$id  ",
        ).forEach { assertEquals(id, YouTubeIds.videoId(it), it) }
    }

    @Test
    fun rejectsWhatIsNotAVideo() {
        listOf(
            null,
            "",
            "https://www.youtube.com/@show",
            "https://www.youtube.com/channel/$channel",
            "https://www.youtube.com/playlist?list=PL123",
            "https://www.youtube.com/watch?v=short",
            "https://example.com/watch?v=$id",
            "https://youtu.be.evil.example/$id",
            "ftp://youtu.be/$id",
            "not a link",
        ).forEach { assertNull(YouTubeIds.videoId(it), it.toString()) }
    }

    @Test
    fun readsChannels() {
        assertEquals(ChannelRef.Id(channel), YouTubeIds.channel(channel))
        assertEquals(ChannelRef.Id(channel), YouTubeIds.channel("https://www.youtube.com/channel/$channel/videos"))
        assertEquals(ChannelRef.Handle("TheShow"), YouTubeIds.channel("@TheShow"))
        assertEquals(ChannelRef.Handle("TheShow"), YouTubeIds.channel("https://www.youtube.com/@TheShow/videos"))
        assertEquals(ChannelRef.Handle("TheShow"), YouTubeIds.channel("youtube.com/@TheShow"))
        assertEquals(ChannelRef.Handle("theshow"), YouTubeIds.channel("https://m.youtube.com/c/theshow"))
        assertEquals(ChannelRef.Username("oldname"), YouTubeIds.channel("https://www.youtube.com/user/oldname"))
    }

    @Test
    fun rejectsWhatIsNotAChannel() {
        listOf(
            null,
            "",
            "TheShow",
            "@a",
            "https://www.youtube.com/watch?v=$id",
            "https://www.youtube.com/channel/notAnId",
            "https://example.com/@TheShow",
        ).forEach { assertNull(YouTubeIds.channel(it), it.toString()) }
    }

    @Test
    fun buildsLinks() {
        assertEquals("https://www.youtube.com/watch?v=$id", YouTubeIds.watchUrl(id))
        assertEquals("https://www.youtube.com/watch?v=$id&t=90s", YouTubeIds.watchUrl(id, 90))
        assertEquals("UU" + "a".repeat(22), YouTubeIds.uploadsPlaylist(channel))
    }
}
