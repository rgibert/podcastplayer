package ca.gibert.podcastplayer.adskip

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RepeatDetectionTest {

    private val rate = Fingerprinter.SAMPLE_RATE

    /** Speech-like test audio: random tone bursts with a syllable-rate envelope. */
    private fun program(seconds: Double, seed: Int): FloatArray {
        val rnd = Random(seed)
        val n = (seconds * rate).toInt()
        val out = FloatArray(n)
        var i = 0
        while (i < n) {
            val len = rnd.nextInt(rate / 10, rate / 3)
            val f1 = rnd.nextDouble(150.0, 400.0)
            val f2 = rnd.nextDouble(500.0, 1_900.0)
            val amp = rnd.nextDouble(0.05, 0.3)
            for (k in 0 until len) {
                if (i + k >= n) break
                val env = sin(PI * k / len)
                val t = (i + k).toDouble() / rate
                out[i + k] = (amp * env * (sin(2 * PI * f1 * t) + 0.6 * sin(2 * PI * f2 * t)) +
                    rnd.nextDouble(-0.01, 0.01)).toFloat()
            }
            i += len
        }
        return out
    }

    private fun fingerprint(vararg parts: FloatArray, gain: Float = 1f): IntArray {
        val fp = Fingerprinter()
        for (p in parts) fp.push(FloatArray(p.size) { p[it] * gain })
        return fp.finish()
    }

    private fun framesFor(seconds: Int) = seconds * 1000 / Fingerprinter.HOP_MS

    @Test
    fun `finds an ad shared by two episodes at different, unaligned offsets`() {
        val ad = program(45.0, seed = 1)
        // 1234 samples is not a multiple of the hop, so the two hash grids don't line up.
        val a = fingerprint(program(120.0, 2), ad, program(200.0, 3))
        val b = fingerprint(program(300.0, 4), FloatArray(1_234), ad, program(90.0, 5), gain = 0.7f)

        val matches = RepeatMatcher.find(a, b, framesFor(20), framesFor(600))

        assertEquals(1, matches.size, "matches: $matches")
        val m = matches.single()
        val startMs = Fingerprinter.timeMs(m.aStart)
        val endMs = Fingerprinter.timeMs(m.aEnd)
        assertTrue(abs(startMs - 120_000) < 1_500, "start $startMs")
        assertTrue(abs(endMs - 165_000) < 1_500, "end $endMs")
        val bStartMs = Fingerprinter.timeMs(m.bStart)
        assertTrue(abs(bStartMs - (300_000 + 1_234 * 1000L / rate)) < 1_500, "b start $bStartMs")
    }

    @Test
    fun `a catalogued ad is found in a new episode of another show`() {
        val ad = program(30.0, seed = 30)
        // The catalog keeps just the ad's hashes, cut from the episode it was found in.
        val source = fingerprint(program(100.0, 31), ad, program(60.0, 32))
        val from = Fingerprinter.indexAt(100_000)
        val to = Fingerprinter.indexAt(130_000)
        val entry = source.copyOfRange(from, to)

        val episode = fingerprint(program(400.0, 33), FloatArray(777), ad, program(50.0, 34), gain = 1.3f)
        val index = RepeatMatcher.Index(episode)
        val matches = RepeatMatcher.find(entry, index, framesFor(15), entry.size)

        assertEquals(1, matches.size, "matches: $matches")
        val startMs = Fingerprinter.timeMs(matches.single().bStart)
        assertTrue(abs(startMs - (400_000 + 777 * 1000L / rate)) < 2_000, "start $startMs")
        assertTrue(matches.single().length > entry.size * 3 / 4, "length ${matches.single().length} of ${entry.size}")
        // Unrelated audio has no match.
        val other = RepeatMatcher.Index(fingerprint(program(300.0, 35)))
        assertEquals(emptyList(), RepeatMatcher.find(entry, other, framesFor(15), entry.size))
    }

    @Test
    fun `finds each of several back-to-back ads that the other episode has apart`() {
        val ad1 = program(30.0, seed = 101)
        val ad2 = program(30.0, seed = 102)
        val ad3 = program(25.0, seed = 103)
        val a = fingerprint(program(100.0, 1), ad1, ad2, ad3, program(100.0, 2))
        val b = fingerprint(program(50.0, 3), ad2, program(40.0, 4), ad3, program(60.0, 5), ad1, program(80.0, 6))

        val matches = RepeatMatcher.find(a, b, framesFor(20), framesFor(600))

        assertEquals(3, matches.size, "matches: $matches")
        val expected = listOf(100_000L to 130_000L, 130_000L to 160_000L, 160_000L to 185_000L)
        for ((m, e) in matches.zip(expected)) {
            assertTrue(abs(Fingerprinter.timeMs(m.aStart) - e.first) < 1_500, "start of $m")
            assertTrue(abs(Fingerprinter.timeMs(m.aEnd) - e.second) < 1_500, "end of $m")
        }
        // Cut apart where they meet, not overlapping.
        for ((x, y) in matches.zipWithNext()) assertTrue(x.aEnd <= y.aStart, "$x overlaps $y")
    }

    @Test
    fun `a short ad in a break of several is found at the neighbour minimum`() {
        val ad1 = program(30.0, seed = 111)
        val spot = program(15.0, seed = 112)
        val ad3 = program(30.0, seed = 113)
        val ad4 = program(60.0, seed = 114)
        val a = fingerprint(program(100.0, 1), ad1, spot, ad3, ad4, program(100.0, 2))
        val b = fingerprint(program(50.0, 3), ad3, program(40.0, 4), spot, program(60.0, 5), ad1, program(30.0, 6), ad4, program(30.0, 7))

        val minFrames = framesFor(20)
        val matches = RepeatMatcher.find(a, b, AdSkipRepository.NEIGHBOUR_MIN_FRAMES, framesFor(600))

        assertEquals(4, matches.size, "matches: $matches")
        val spans = matches.map { Span(Fingerprinter.timeMs(it.aStart), Fingerprinter.timeMs(it.aEnd)) }
        val (long, short) = matches.zip(spans).partition { it.first.length >= minFrames }
        assertEquals(1, short.size)
        assertEquals(short.map { it.second }, SegmentMath.nextToAds(short.map { it.second }, long.map { it.second }))
        // Together they cover the break as one span, ready to skip in one go.
        val union = SegmentMath.union(spans)
        assertEquals(1, union.size, "union: $union")
        assertTrue(abs(union.single().startMs - 100_000) < 1_500 && abs(union.single().endMs - 235_000) < 1_500, "union: $union")
    }

    @Test
    fun `a catalogued ad played twice in a row is found both times`() {
        val ad = program(30.0, seed = 40)
        val entry = fingerprint(program(10.0, 41), ad, program(10.0, 42))
            .copyOfRange(Fingerprinter.indexAt(10_000), Fingerprinter.indexAt(40_000))
        val episode = fingerprint(program(60.0, 43), ad, ad, program(60.0, 44))

        val matches = RepeatMatcher.find(entry, RepeatMatcher.Index(episode), framesFor(15), entry.size)
            .sortedBy { it.bStart }

        assertEquals(2, matches.size, "matches: $matches")
        assertTrue(abs(Fingerprinter.timeMs(matches[0].bStart) - 60_000) < 2_000, "first ${matches[0]}")
        assertTrue(abs(Fingerprinter.timeMs(matches[1].bStart) - 90_000) < 2_000, "second ${matches[1]}")
    }

    @Test
    fun `unrelated episodes and silence do not match`() {
        val silence = FloatArray(60 * rate)
        val a = fingerprint(program(200.0, 10), silence)
        val b = fingerprint(silence, program(200.0, 11))
        assertEquals(emptyList(), RepeatMatcher.find(a, b, framesFor(20), framesFor(600)))
    }

    @Test
    fun `short repeats below the minimum are ignored`() {
        val jingle = program(8.0, seed = 20)
        val a = fingerprint(program(100.0, 21), jingle, program(100.0, 22))
        val b = fingerprint(program(50.0, 23), jingle, program(100.0, 24))
        assertEquals(emptyList(), RepeatMatcher.find(a, b, framesFor(20), framesFor(600)))
    }

    @Test
    fun `hashes survive a round trip through bytes`() {
        val hashes = intArrayOf(0, 1, -1, Int.MAX_VALUE, Int.MIN_VALUE, 0x1234_5678)
        assertContentEquals(hashes, Fingerprinter.fromBytes(Fingerprinter.toBytes(hashes)))
    }

    @Test
    fun `downsampler mixes to mono at the fingerprint rate`() {
        val collected = mutableListOf<Float>()
        val d = Downsampler(48_000, 2) { buf, n -> for (i in 0 until n) collected += buf[i] }
        val seconds = 2
        val frames = 48_000 * seconds
        val stereo = FloatArray(frames * 2) { if (it % 2 == 0) 0.5f else -0.1f }
        d.push(stereo, frames)
        d.flush()
        assertEquals(rate * seconds, collected.size)
        assertTrue(collected.all { abs(it - 0.2f) < 1e-4f })
    }
}
