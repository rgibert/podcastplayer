package ca.gibert.podcastplayer.adskip

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.IOException
import java.nio.ByteOrder
import kotlin.coroutines.cancellation.CancellationException

/** Decodes a local audio file with the platform codecs and fingerprints it as it goes. */
object PcmDecoder {
    private const val TIMEOUT_US = 10_000L

    /** How often [fingerprint] hands out a resume point. */
    private const val CHECKPOINT_INTERVAL_NS = 20_000_000_000L

    /**
     * Audio decoded again before the resume point: enough for the first frame (256 ms) and the
     * one before it, plus slack for seeking to the nearest sync frame.
     */
    private const val PREROLL_MS = 1_000L

    /**
     * Returns the file's [Fingerprinter] hashes. [isStopped] is polled so a cancelled worker
     * stops promptly; [onProgress] gets the fraction of the file read so far (0..1).
     * Throws [IOException] for files the platform can't decode.
     *
     * Resumable: [onCheckpoint] gets the hashes so far every 20 seconds or so and once more when
     * stopped (just before the [CancellationException]). Passing them back as [resume] carries on
     * from there instead of decoding the whole file again.
     */
    suspend fun fingerprint(
        path: String,
        isStopped: () -> Boolean,
        onProgress: (Float) -> Unit = {},
        resume: IntArray? = null,
        onCheckpoint: suspend (IntArray) -> Unit = {},
    ): IntArray {
        val resumeFrom = resume?.size ?: 0
        val fingerprinter = Fingerprinter(resume?.takeIf { it.isNotEmpty() })
        var aligned = resumeFrom == 0
        var lastCheckpoint = System.nanoTime()
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track")
            extractor.selectTrack(track)
            val inputFormat = extractor.getTrackFormat(track)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: throw IOException("Unknown audio type")
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()
            if (resumeFrom > 0) {
                val fromMs = Fingerprinter.timeMs(resumeFrom) - PREROLL_MS
                if (fromMs > 0) extractor.seekTo(fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }
            var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var floatPcm = false
            var downsampler: Downsampler? = null
            var scratch = FloatArray(0)
            val info = MediaCodec.BufferInfo()
            var inputDone = false

            while (true) {
                if (isStopped()) {
                    onCheckpoint(fingerprinter.snapshot())
                    throw CancellationException("Analysis stopped")
                }
                val now = System.nanoTime()
                if (now - lastCheckpoint > CHECKPOINT_INTERVAL_NS) {
                    lastCheckpoint = now
                    onCheckpoint(fingerprinter.snapshot())
                }
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inIndex) ?: throw IOException("No input buffer")
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val timeUs = extractor.sampleTime
                            decoder.queueInputBuffer(inIndex, 0, size, timeUs, 0)
                            extractor.advance()
                            if (durationUs > 0) onProgress((timeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        }
                    }
                }

                val outIndex = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = decoder.outputFormat
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    downsampler?.flush()
                    downsampler = null
                } else if (outIndex >= 0) {
                    val out = decoder.getOutputBuffer(outIndex)
                    if (out != null && info.size > 0 && channels > 0) {
                        if (!aligned) {
                            // First audio after seeking back: say which hash it starts at.
                            aligned = true
                            fingerprinter.startAt(Fingerprinter.firstIndexFrom(info.presentationTimeUs / 1000))
                        }
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        out.order(ByteOrder.nativeOrder())
                        val samples = if (floatPcm) info.size / 4 else info.size / 2
                        if (scratch.size < samples) scratch = FloatArray(samples)
                        if (floatPcm) {
                            out.asFloatBuffer().get(scratch, 0, samples)
                        } else {
                            val shorts = out.asShortBuffer()
                            for (k in 0 until samples) scratch[k] = shorts.get(k) / 32768f
                        }
                        val d = downsampler ?: Downsampler(rate, channels) { buf, n -> fingerprinter.push(buf, n) }
                            .also { downsampler = it }
                        d.push(scratch, samples / channels)
                    }
                    decoder.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            downsampler?.flush()
            return fingerprinter.finish()
        } catch (e: CancellationException) {
            // Extends IllegalStateException, so it must be let through before the catch below.
            throw e
        } catch (e: MediaCodec.CodecException) {
            // Extends IllegalStateException; its details say why the codec gave up.
            throw IOException(
                "Audio could not be decoded (${codec?.name}, error ${e.errorCode}, " +
                    "transient ${e.isTransient}, recoverable ${e.isRecoverable}, " +
                    "resumed ${resumeFrom > 0}): ${e.diagnosticInfo}",
                e,
            )
        } catch (e: IllegalStateException) {
            throw IOException("Audio could not be decoded", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("Audio could not be decoded", e)
        } finally {
            codec?.let {
                runCatching { it.stop() }
                runCatching { it.release() }
            }
            extractor.release()
        }
    }
}
