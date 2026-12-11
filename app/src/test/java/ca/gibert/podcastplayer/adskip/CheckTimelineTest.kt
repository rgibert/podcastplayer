package ca.gibert.podcastplayer.adskip

import ca.gibert.podcastplayer.adskip.CheckTimeline.Sample
import ca.gibert.podcastplayer.adskip.CheckTimeline.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CheckTimelineTest {

    @Test
    fun eachStretchCountsUnderTheStateThatOpensIt() {
        val t = CheckTimeline()
        t.sample(Sample(atMs = 0, cpuMs = 0, State.VISIBLE, screenOn = true, progress = 0f))
        t.sample(Sample(atMs = 10_000, cpuMs = 9_000, State.BACKGROUND, screenOn = false, progress = 0.5f))
        t.sample(Sample(atMs = 30_000, cpuMs = 13_000, State.BACKGROUND, screenOn = false, progress = 0.75f))

        assertEquals(10_000, t.totals(State.VISIBLE).wallMs)
        assertEquals(9_000, t.totals(State.VISIBLE).cpuMs)
        assertEquals(20_000, t.totals(State.BACKGROUND).wallMs)
        assertEquals(4_000, t.totals(State.BACKGROUND).cpuMs)
        assertEquals(20_000, t.screenOffMs)
        assertEquals(30_000, t.wallMs)
        assertEquals(State.VISIBLE, t.startState)
        assertEquals(State.BACKGROUND, t.endState)
        assertEquals(State.BACKGROUND, t.mostly())
        assertEquals(0.9, t.cpuRatio(State.VISIBLE)!!, 1e-9)
        assertEquals(0.2, t.cpuRatio(State.BACKGROUND)!!, 1e-9)
    }

    @Test
    fun speedIsAudioSecondsPerSecondWhileDecoding() {
        val t = CheckTimeline()
        // A one-hour episode: half of it in 10 s on screen, a quarter in 20 s in the background.
        t.sample(Sample(0, 0, State.VISIBLE, true, 0f))
        t.sample(Sample(10_000, 0, State.BACKGROUND, true, 0.5f))
        t.sample(Sample(30_000, 0, State.BACKGROUND, true, 0.75f))

        assertEquals(180.0, t.speed(State.VISIBLE, 3_600)!!, 1e-3)
        assertEquals(45.0, t.speed(State.BACKGROUND, 3_600)!!, 1e-3)
        assertNull(t.speed(State.FOREGROUND_SERVICE, 3_600))
        assertNull(t.speed(State.VISIBLE, null))
    }

    @Test
    fun timeAfterDecodingDoesNotLowerTheSpeed() {
        val t = CheckTimeline()
        t.sample(Sample(0, 0, State.BACKGROUND, true, 0f))
        t.sample(Sample(10_000, 0, State.BACKGROUND, true, 1f))
        // Matching, with the progress at 1.
        t.sample(Sample(60_000, 0, State.BACKGROUND, true, 1f))

        assertEquals(60_000, t.totals(State.BACKGROUND).wallMs)
        assertEquals(10_000, t.totals(State.BACKGROUND).decodeMs)
        assertEquals(360.0, t.speed(State.BACKGROUND, 3_600)!!, 1e-3)
    }

    @Test
    fun tooShortToTellGivesNoSpeed() {
        val t = CheckTimeline()
        t.sample(Sample(0, 0, State.VISIBLE, true, 0f))
        t.sample(Sample(2_000, 0, State.VISIBLE, true, 0.1f))

        assertNull(t.speed(State.VISIBLE, 3_600))
        assertNull(t.cpuRatio(State.VISIBLE))
    }

    @Test
    fun progressGoingBackIsIgnored() {
        val t = CheckTimeline()
        // A resumed check starts from its saved progress; the decoder may report a little less.
        t.sample(Sample(0, 0, State.BACKGROUND, true, 0.5f))
        t.sample(Sample(10_000, 0, State.BACKGROUND, true, 0.49f))
        t.sample(Sample(20_000, 0, State.BACKGROUND, true, 0.59f))

        assertEquals(0.1f, t.totals(State.BACKGROUND).decoded, 1e-6f)
    }
}
