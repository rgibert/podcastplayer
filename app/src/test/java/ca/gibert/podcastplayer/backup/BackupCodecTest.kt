package ca.gibert.podcastplayer.backup

import ca.gibert.podcastplayer.data.db.AutoAddMode
import ca.gibert.podcastplayer.data.db.EpisodeEntity
import ca.gibert.podcastplayer.data.db.PlayedState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackupCodecTest {

    private val sample = BackupFile(
        createdAt = "2026-12-05T19:00:00Z",
        subscriptions = listOf(
            BackupPodcast("https://a/feed", "A", 1, BackupPodcastSettings(speed = 1.5f, autoAddToQueue = AutoAddMode.TOP)),
        ),
        folders = listOf(BackupFolder("News", 2, listOf("https://a/feed"))),
        episodes = listOf(
            BackupEpisode("https://a/feed", "g1", "https://a/1.mp3", PlayedState.IN_PROGRESS, 61_000, lastPlayedAt = 10),
            BackupEpisode("https://a/feed", "g2", "https://a/2.mp3", archived = true),
        ),
        upNext = listOf(BackupEpisodeRef("https://a/feed", "g1", "https://a/1.mp3")),
    )

    @Test
    fun roundTrips() {
        assertEquals(sample, BackupCodec.decode(BackupCodec.encode(sample)))
    }

    @Test
    fun toleratesUnknownFieldsAndValues() {
        val text = """{"formatVersion":1,"future":true,"subscriptions":[{"feedUrl":"https://a/feed",
            "settings":{"autoAddToQueue":"SIDEWAYS"}}],"episodes":[{"feedUrl":"https://a/feed","guid":"g","playedState":"HALF"}]}"""
        val file = BackupCodec.decode(text)
        assertEquals(AutoAddMode.OFF, file.subscriptions.single().settings!!.autoAddToQueue)
        assertEquals(PlayedState.UNPLAYED, file.episodes.single().playedState)
    }

    @Test
    fun rejectsNewerFormats() {
        assertFailsWith<IllegalArgumentException> { BackupCodec.decode("""{"formatVersion":99}""") }
    }

    @Test
    fun backupReplacesUntouchedOrOlderLocalState() {
        val backup = BackupEpisode("https://a/feed", "g1", playedState = PlayedState.PLAYED, playedAt = 500)
        assertTrue(BackupCodec.backupWins(episode(), backup))
        assertTrue(BackupCodec.backupWins(episode(PlayedState.IN_PROGRESS, 1_000, lastPlayedAt = 100), backup))
        assertFalse(BackupCodec.backupWins(episode(PlayedState.IN_PROGRESS, 1_000, lastPlayedAt = 900), backup))
    }

    private fun episode(state: PlayedState = PlayedState.UNPLAYED, positionMs: Long = 0, lastPlayedAt: Long? = null) =
        EpisodeEntity(
            id = 1, podcastId = 1, guid = "g1", title = "t", description = null, pubDate = 0, durationSec = null,
            enclosureUrl = "https://a/1.mp3", enclosureType = null, enclosureLength = null, imageUrl = null,
            playedState = state, positionMs = positionMs, lastPlayedAt = lastPlayedAt,
        )
}
