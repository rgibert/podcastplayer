package ca.gibert.podcastplayer.playback

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class StreamHandoffTest {
    @Test
    fun recognisesStreams() {
        assertTrue(MediaItemFactory.isStreamUri("https://example.com/ep.mp3"))
        assertTrue(MediaItemFactory.isStreamUri("HTTP://example.com/ep.mp3"))
        assertFalse(MediaItemFactory.isStreamUri("file:///data/user/0/app/files/episodes/1.mp3"))
        assertFalse(MediaItemFactory.isStreamUri("/data/episodes/1.mp3"))
        assertFalse(MediaItemFactory.isStreamUri(null))
    }

    @Test
    fun reportsAStallOnlyWhenNothingStarts() {
        val scope = TestScope(StandardTestDispatcher())
        val stalls = mutableListOf<Pair<String, String?>>()
        val monitor = PlaybackStartMonitor(scope, timeoutMs = 1_000) { source, host -> stalls += source to host }

        monitor.begin(PlaybackStartMonitor.START, "stream", "cdn.example.com")
        assertTrue(monitor.isActive)
        scope.advanceTimeBy(999)
        scope.runCurrent()
        assertTrue(stalls.isEmpty())
        scope.advanceTimeBy(2)
        scope.runCurrent()
        assertEquals<List<Pair<String, String?>>>(listOf("stream" to "cdn.example.com"), stalls)
        assertFalse(monitor.isActive)

        monitor.begin(PlaybackStartMonitor.START, "download", null)
        monitor.started()
        scope.advanceTimeBy(5_000)
        scope.runCurrent()
        assertEquals(1, stalls.size)

        monitor.begin(PlaybackStartMonitor.START, "stream", null)
        monitor.cancel()
        scope.advanceTimeBy(5_000)
        scope.runCurrent()
        assertEquals(1, stalls.size)
    }
}
