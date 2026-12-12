package ca.gibert.podcastplayer.adskip

import java.util.EnumMap

/**
 * Splits one ad check's running time by what the app's process was doing, so that checks run in
 * the background can be compared with checks run while the app was open. Plain Kotlin: the
 * Android calls that read the process's state are in [AdCheckTrace].
 *
 * Each stretch between two [sample]s is counted under the state of the sample that opens it.
 */
internal class CheckTimeline {

    /** The process's priority, roughly as the scheduler sees it. */
    enum class State(val tag: String) {
        /** An activity is on screen: the top-app scheduling group. */
        VISIBLE("visible"),

        /** A foreground service (playback) or something else the user perceives. */
        FOREGROUND_SERVICE("fgs"),

        /** Nothing the user sees: the background scheduling group. */
        BACKGROUND("background"),
    }

    class Sample(
        /** Monotonic time, in milliseconds. */
        val atMs: Long,
        /** CPU time the process has used so far, in milliseconds. */
        val cpuMs: Long,
        val state: State,
        val screenOn: Boolean,
        /** The check's progress, 0..1; below 1 while the audio is being decoded. */
        val progress: Float,
    )

    class Totals {
        var wallMs = 0L
        var cpuMs = 0L

        /** Part of [wallMs] spent decoding. */
        var decodeMs = 0L

        /** Progress made while decoding (a fraction of the file). */
        var decoded = 0f
    }

    private val totals = EnumMap<State, Totals>(State::class.java)
    private var first: Sample? = null
    private var last: Sample? = null

    var screenOffMs = 0L
        private set

    val startState: State? get() = first?.state
    val endState: State? get() = last?.state

    fun sample(s: Sample) {
        val prev = last
        if (prev == null) {
            first = s
        } else {
            val dt = s.atMs - prev.atMs
            if (dt < 0) return
            val t = totals.getOrPut(prev.state, ::Totals)
            t.wallMs += dt
            t.cpuMs += (s.cpuMs - prev.cpuMs).coerceAtLeast(0)
            if (prev.progress < 1f) {
                t.decodeMs += dt
                t.decoded += (s.progress - prev.progress).coerceAtLeast(0f)
            }
            if (!prev.screenOn) screenOffMs += dt
        }
        last = s
    }

    fun totals(state: State): Totals = totals[state] ?: Totals()

    val wallMs: Long get() = totals.values.sumOf { it.wallMs }
    val cpuMs: Long get() = totals.values.sumOf { it.cpuMs }

    /** The state the check spent the most time in. */
    fun mostly(): State? = totals.maxByOrNull { it.value.wallMs }?.key

    /**
     * Seconds of audio decoded per second while decoding in [state] (so 30 means 30× real
     * time), or null when there was too little decoding in that state to tell.
     */
    fun speed(state: State, durationSec: Long?): Double? {
        val t = totals[state] ?: return null
        if (durationSec == null || durationSec <= 0 || t.decodeMs < MIN_DECODE_MS || t.decoded <= 0f) return null
        return t.decoded * durationSec / (t.decodeMs / 1000.0)
    }

    /** CPU time over wall time in [state]; low values mean the process mostly waited. */
    fun cpuRatio(state: State): Double? {
        val t = totals[state] ?: return null
        if (t.wallMs < MIN_DECODE_MS) return null
        return t.cpuMs.toDouble() / t.wallMs
    }

    companion object {
        /** Below this, a speed is mostly noise from the one-second sampling. */
        const val MIN_DECODE_MS = 5_000L
    }
}
