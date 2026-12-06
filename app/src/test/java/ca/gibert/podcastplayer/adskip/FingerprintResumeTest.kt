package ca.gibert.podcastplayer.adskip

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FingerprintResumeTest {

    private val hop = Fingerprinter.HOP

    private fun audio(seconds: Int, seed: Int): FloatArray {
        val rnd = Random(seed)
        val rate = Fingerprinter.SAMPLE_RATE
        return FloatArray(seconds * rate) { i ->
            val t = i.toDouble() / rate
            (0.2 * sin(2 * PI * (300 + 200 * sin(t)) * t) + rnd.nextDouble(-0.05, 0.05)).toFloat()
        }
    }

    private fun full(samples: FloatArray): IntArray = Fingerprinter().apply { push(samples) }.finish()

    /** Resumes from the first [kept] hashes, decoding again from hash [from] (hop-aligned). */
    private fun resumed(samples: FloatArray, kept: Int, from: Int): IntArray {
        val first = full(samples).copyOf(kept)
        val fp = Fingerprinter(first)
        fp.startAt(from)
        fp.push(samples.copyOfRange(from * hop, samples.size))
        return fp.finish()
    }

    @Test
    fun `resuming from a saved point gives the same hashes as one run`() {
        val samples = audio(60, seed = 7)
        val expected = full(samples)
        for (kept in listOf(1, 100, 400, expected.size - 1)) {
            // Start a little before the saved point, as the decoder does after seeking back.
            val from = (kept - 20).coerceAtLeast(0)
            assertContentEquals(expected, resumed(samples, kept, from), "kept $kept")
        }
    }

    @Test
    fun `audio starting past the saved point leaves a quiet gap rather than shifting later hashes`() {
        val samples = audio(30, seed = 3)
        val expected = full(samples)
        val result = resumed(samples, kept = 100, from = 110)
        assertEquals(expected.size, result.size)
        for (i in 100 until 110) assertEquals(0, result[i], "gap at $i")
        assertContentEquals(expected.copyOfRange(110, expected.size), result.copyOfRange(110, result.size))
    }

    @Test
    fun `first hash index of audio starting at a time`() {
        assertEquals(0, Fingerprinter.firstIndexFrom(0))
        assertEquals(10, Fingerprinter.firstIndexFrom(10L * Fingerprinter.HOP_MS))
        assertEquals(10, Fingerprinter.firstIndexFrom(10L * Fingerprinter.HOP_MS + 20))
        // A resumed run's hashes line up with the times of a fresh one.
        val k = Fingerprinter.firstIndexFrom(5_000)
        assertTrue(kotlin.math.abs(Fingerprinter.timeMs(k) - (5_000 + Fingerprinter.timeMs(0))) <= Fingerprinter.HOP_MS / 2)
    }
}
