package ca.gibert.podcastplayer.sync

import ca.gibert.podcastplayer.data.db.PendingEpisodeAction
import ca.gibert.podcastplayer.data.db.SyncAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GpodderModelsTest {

    @Test
    fun formatsUtcSecondsWithoutZone() {
        assertEquals("2009-12-12T09:00:00", GpodderTime.format(1_260_608_400_999))
    }

    @Test
    fun parsesTheFormatsServersSend() {
        val expected = 1_260_608_400_000
        assertEquals(expected, GpodderTime.parse("2009-12-12T09:00:00"))
        assertEquals(expected, GpodderTime.parse("2009-12-12T09:00:00Z"))
        assertEquals(expected, GpodderTime.parse("2009-12-12T10:00:00+01:00"))
        assertEquals(expected + 500, GpodderTime.parse("2009-12-12T09:00:00.500Z"))
        assertEquals(expected, GpodderTime.parse("1260608400"))
        assertNull(GpodderTime.parse(""))
        assertNull(GpodderTime.parse("yesterday"))
    }

    @Test
    fun playNearTheEndIsPlayed() {
        val a = action("play", position = 1780, total = 1800)
        assertEquals(RemoteChange.Played, SyncMapping.interpret(a, playedThresholdSec = 30))
        assertEquals(RemoteChange.Progress(1_780_000), SyncMapping.interpret(a, playedThresholdSec = 0))
    }

    @Test
    fun playWithoutTotalIsProgress() {
        assertEquals(RemoteChange.Progress(42_000), SyncMapping.interpret(action("play", position = 42, total = null), 30))
    }

    @Test
    fun newIsUnplayedAndOtherActionsAreIgnored() {
        assertEquals(RemoteChange.Unplayed, SyncMapping.interpret(action("NEW"), 30))
        assertNull(SyncMapping.interpret(action("download"), 30))
        assertNull(SyncMapping.interpret(action("delete"), 30))
        assertNull(SyncMapping.interpret(action("play", position = null), 30))
    }

    @Test
    fun newestChangeWins() {
        assertTrue(SyncMapping.remoteWins(remoteMs = 2_000, localChangedMs = 1_000, pendingMs = null))
        assertFalse(SyncMapping.remoteWins(remoteMs = 1_000, localChangedMs = 2_000, pendingMs = null))
        assertFalse(SyncMapping.remoteWins(remoteMs = 3_000, localChangedMs = 1_000, pendingMs = 4_000))
        assertTrue(SyncMapping.remoteWins(remoteMs = 3_000, localChangedMs = null, pendingMs = null))
    }

    @Test
    fun ownUploadEchoedBackDoesNotWin() {
        // Local change at 09:00:00.750 is uploaded as 09:00:00 and comes back from the server.
        val local = 1_260_608_400_750
        val echoed = GpodderTime.parse(GpodderTime.format(local))!!
        assertFalse(SyncMapping.remoteWins(echoed, local, pendingMs = null))
    }

    @Test
    fun mapsPendingActionsToGpodder() {
        val play = SyncMapping.toGpodder(
            PendingEpisodeAction("https://f/feed", "https://f/ep.mp3", "g1", SyncAction.PLAY, 1_260_608_400_000, 0, 120, 600),
            "dev-1",
        )
        assertEquals("play", play.action)
        assertEquals(0L, play.started)
        assertEquals(120L, play.position)
        assertEquals(600L, play.total)
        assertEquals("2009-12-12T09:00:00", play.timestamp)
        assertEquals("dev-1", play.device)

        val new = SyncMapping.toGpodder(
            PendingEpisodeAction("https://f/feed", "https://f/ep.mp3", "g1", SyncAction.NEW, 1_260_608_400_000),
            "dev-1",
        )
        assertEquals("new", new.action)
        assertNull(new.position)
        assertNull(new.total)
    }

    private fun action(name: String, position: Long? = 0, total: Long? = null) = GpodderEpisodeAction(
        podcast = "https://f/feed",
        episode = "https://f/ep.mp3",
        action = name,
        timestamp = "2009-12-12T09:00:00",
        position = position,
        total = total,
    )
}
