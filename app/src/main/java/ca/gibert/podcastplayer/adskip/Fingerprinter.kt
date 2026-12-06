package ca.gibert.podcastplayer.adskip

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Audio fingerprint in the style of Haitsma & Kalker: one 32-bit hash per [HOP] samples, from
 * whether the energy difference between neighbouring frequency bands (300–2000 Hz) rose or fell
 * since the previous frame. The hashes survive re-encoding and volume changes, so the same
 * sponsor read in two episodes gives nearly the same run of hashes.
 *
 * Feed mono samples at [SAMPLE_RATE] with [push], then call [finish]. Quiet frames hash to 0,
 * which [RepeatMatcher] treats as "no information", so silence never matches silence.
 *
 * To resume an interrupted run, pass the hashes made so far as [resume] and, before pushing
 * audio that starts somewhat earlier than where they end, call [startAt] with the index of the
 * hash that audio's first hash stands for. Hashes already in [resume] aren't made again.
 */
class Fingerprinter(resume: IntArray? = null) {
    private val ring = FloatArray(FRAME)
    private var pos = 0
    private var filled = 0
    private var sinceHop = 0

    private val re = FloatArray(FRAME)
    private val im = FloatArray(FRAME)
    private val energies = FloatArray(BANDS)
    private var previous: FloatArray? = null

    private var out = resume?.copyOf(maxOf(4096, resume.size * 2)) ?: IntArray(4096)
    private var count = resume?.size ?: 0

    /** Index of the next hash this instance makes; below [count] while catching up on a resume. */
    private var nextIndex = 0

    /** Hashes made (or resumed) so far. */
    val size: Int get() = count

    /**
     * Sets where the audio pushed next sits: its first hash stands for hash [index]. Hashes the
     * resumed run already has are skipped; if [index] is past them, the gap is filled with
     * "quiet" hashes, which never match anything.
     */
    fun startAt(index: Int) {
        require(index >= 0)
        nextIndex = index
        while (count < index) append(0)
    }

    /** A copy of the hashes so far, for saving a resume point. */
    fun snapshot(): IntArray = out.copyOf(count)

    fun push(samples: FloatArray, n: Int = samples.size) {
        for (k in 0 until n) {
            ring[pos] = samples[k]
            pos = if (pos == FRAME - 1) 0 else pos + 1
            if (filled < FRAME) filled++
            sinceHop++
            if (filled == FRAME && sinceHop >= HOP) {
                sinceHop = 0
                frame()
            }
        }
    }

    fun finish(): IntArray = out.copyOf(count)

    private fun frame() {
        var sumSq = 0.0
        for (k in 0 until FRAME) {
            val s = ring[(pos + k) % FRAME]
            sumSq += s * s
            re[k] = s * WINDOW[k]
            im[k] = 0f
        }
        Fft.transform(re, im)
        for (b in 0 until BANDS) {
            var e = 0f
            for (bin in BAND_EDGES[b] until BAND_EDGES[b + 1]) e += re[bin] * re[bin] + im[bin] * im[bin]
            energies[b] = e
        }
        val prev = previous
        if (prev == null) {
            previous = energies.copyOf()
            return
        }
        val quiet = sqrt(sumSq / FRAME) < SILENCE_RMS
        var hash = 0
        if (!quiet) {
            for (m in 0 until BANDS - 1) {
                val d = (energies[m] - energies[m + 1]) - (prev[m] - prev[m + 1])
                if (d > 0) hash = hash or (1 shl m)
            }
            if (hash == 0) hash = 1 // 0 is reserved for "quiet"
        }
        energies.copyInto(prev)
        // While catching up after a resume, the hash is already known.
        if (nextIndex++ >= count) append(hash)
    }

    private fun append(h: Int) {
        if (count == out.size) out = out.copyOf(out.size * 2)
        out[count++] = h
    }

    companion object {
        /** Bumped whenever hashes change meaning; stored fingerprints of other versions are ignored. */
        const val VERSION = 1
        const val SAMPLE_RATE = 8_000
        const val FRAME = 2_048
        const val HOP = 512
        const val HOP_MS = HOP * 1000 / SAMPLE_RATE // 64 ms
        private const val BANDS = 33
        private const val MIN_HZ = 300.0
        private const val MAX_HZ = 2_000.0
        private const val SILENCE_RMS = 0.003

        private val WINDOW = FloatArray(FRAME) { (0.5 - 0.5 * cos(2 * PI * it / (FRAME - 1))).toFloat() }

        private val BAND_EDGES = IntArray(BANDS + 1) { i ->
            val hz = MIN_HZ * (MAX_HZ / MIN_HZ).pow(i.toDouble() / BANDS)
            (hz * FRAME / SAMPLE_RATE).roundToInt()
        }

        /** Start of the audio hash [index] describes, in ms. Hash 0 comes from the second frame. */
        fun timeMs(index: Int): Long = (index.toLong() + 1) * HOP_MS + (FRAME / 2) * 1000L / SAMPLE_RATE - HOP_MS / 2

        fun indexAt(ms: Long): Int = ((ms - timeMs(0)) / HOP_MS).toInt().coerceAtLeast(0)

        /**
         * Index of the first hash made from audio starting at [ms] (its first hash is hash 0 of a
         * fresh run shifted by [ms]), rounded to the nearest hop.
         */
        fun firstIndexFrom(ms: Long): Int = ((ms + HOP_MS / 2) / HOP_MS).toInt().coerceAtLeast(0)

        fun toBytes(hashes: IntArray): ByteArray {
            val buf = ByteBuffer.allocate(hashes.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            buf.asIntBuffer().put(hashes)
            return buf.array()
        }

        fun fromBytes(bytes: ByteArray): IntArray {
            val ints = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            return IntArray(ints.remaining()).also { ints.get(it) }
        }
    }
}

/** In-place iterative radix-2 FFT for [Fingerprinter.FRAME]-sized frames. */
internal object Fft {
    private const val N = Fingerprinter.FRAME
    private val COS = FloatArray(N / 2) { cos(-2 * PI * it / N).toFloat() }
    private val SIN = FloatArray(N / 2) { sin(-2 * PI * it / N).toFloat() }
    private val REV = IntArray(N).also { rev ->
        val bits = Integer.numberOfTrailingZeros(N)
        for (i in 0 until N) rev[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun transform(re: FloatArray, im: FloatArray) {
        for (i in 0 until N) {
            val j = REV[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var size = 2
        while (size <= N) {
            val half = size / 2
            val step = N / size
            var start = 0
            while (start < N) {
                var t = 0
                for (k in start until start + half) {
                    val wr = COS[t]
                    val wi = SIN[t]
                    val l = k + half
                    val xr = re[l] * wr - im[l] * wi
                    val xi = re[l] * wi + im[l] * wr
                    re[l] = re[k] - xr
                    im[l] = im[k] - xi
                    re[k] += xr
                    im[k] += xi
                    t += step
                }
                start += size
            }
            size *= 2
        }
    }
}

/**
 * Downmixes interleaved PCM to mono and decimates it to [Fingerprinter.SAMPLE_RATE] by averaging
 * the input samples that fall in each output sample (a box low-pass, enough for hashes that only
 * look below 2 kHz).
 */
class Downsampler(private val inRate: Int, private val channels: Int, private val sink: (FloatArray, Int) -> Unit) {
    private val outRate = Fingerprinter.SAMPLE_RATE
    private val buffer = FloatArray(1024)
    private var buffered = 0
    private var acc = 0f
    private var accCount = 0
    private var phase = 0L

    init {
        require(inRate >= outRate) { "Sample rate $inRate is below ${Fingerprinter.SAMPLE_RATE}" }
        require(channels >= 1)
    }

    /** [samples] holds [frames] interleaved frames of [channels] samples each, in -1..1. */
    fun push(samples: FloatArray, frames: Int) {
        var i = 0
        for (f in 0 until frames) {
            var mono = 0f
            for (c in 0 until channels) mono += samples[i++]
            acc += mono / channels
            accCount++
            phase += outRate
            if (phase >= inRate) {
                phase -= inRate
                buffer[buffered++] = acc / accCount
                acc = 0f
                accCount = 0
                if (buffered == buffer.size) flush()
            }
        }
    }

    fun flush() {
        if (buffered > 0) sink(buffer, buffered)
        buffered = 0
    }
}
