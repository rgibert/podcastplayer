package ca.gibert.podcastplayer.adskip

import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.work.WorkInfo
import io.sentry.ISpan
import io.sentry.ITransaction
import io.sentry.MeasurementUnit
import io.sentry.Sentry
import io.sentry.SpanStatus
import io.sentry.TransactionOptions
import kotlinx.coroutines.CancellationException

/**
 * One run of one ad check as a Sentry performance transaction (`ad.check`), to find out why
 * checks are slower in the background. It records:
 * - how long the check ran in each process state (on screen, foreground service, background),
 *   how fast it decoded in each, and how much CPU the process got in each ([CheckTimeline]),
 * - how the run ended (`outcome`), and WorkManager's `stop_reason` when the system stopped it,
 * - the app's standby bucket, battery saver, Doze, charging and thermal state,
 * - child spans for the phases of [AdSkipRepository.analyze].
 *
 * A run that is stopped and resumed later is a separate transaction each time; `resumed` tells
 * them apart, and `ad_check.queue_ms` on the finishing run is the time since it was queued.
 *
 * Process CPU time doesn't include the platform's software decoders, which run in their own
 * process (media.swcodec) on Android 10 and up, so the CPU ratios cover the fingerprinting only.
 *
 * Nothing is sampled when the transaction isn't (tracing off or not picked by the sample rate).
 */
class AdCheckTrace(
    private val context: Context,
    manual: Boolean,
    resumed: Boolean,
    private val durationSec: Long?,
) {
    private val tx: ITransaction = Sentry.startTransaction(
        NAME,
        NAME,
        TransactionOptions().apply { isBindToScope = false },
    )
    private val sampling = !tx.isNoOp
    private val timeline = CheckTimeline()
    private var finished = false

    /** Parent for the check's phases; null when nothing is recorded. */
    val span: ISpan? = tx.takeIf { sampling }

    init {
        if (sampling) {
            tx.setTag("manual", manual.toString())
            tx.setTag("resumed", resumed.toString())
            standbyBucket()?.let { tx.setTag("standby_bucket", it) }
            tx.setTag("start_power_save", power().isPowerSaveMode.toString())
            tx.setTag("start_device_idle", power().isDeviceIdleMode.toString())
            tx.setTag("start_charging", charging().toString())
            durationSec?.let { tx.setData("episode_duration_sec", it) }
        }
    }

    /** Called about once a second while the check runs. Thread-safe. */
    @Synchronized
    fun sample(progress: Float) {
        if (!sampling || finished) return
        timeline.sample(
            CheckTimeline.Sample(
                atMs = SystemClock.elapsedRealtime(),
                cpuMs = Process.getElapsedCpuTime(),
                state = processState(),
                screenOn = power().isInteractive,
                progress = progress,
            ),
        )
    }

    /**
     * Ends the transaction; later calls do nothing. [stopReason] is WorkManager's, for a run
     * the system stopped; [queuedAt] is when the check was queued, for one that is done.
     */
    @Synchronized
    fun finish(
        outcome: Outcome,
        progress: Float,
        stopReason: Int? = null,
        queuedAt: Long? = null,
        error: Throwable? = null,
    ) {
        if (finished) return
        if (sampling) {
            timeline.sample(
                CheckTimeline.Sample(
                    SystemClock.elapsedRealtime(),
                    Process.getElapsedCpuTime(),
                    processState(),
                    power().isInteractive,
                    progress,
                ),
            )
        }
        finished = true
        if (!sampling) {
            tx.finish(outcome.status)
            return
        }
        tx.setTag("outcome", outcome.tag)
        stopReason?.let { tx.setTag("stop_reason", stopReasonName(it)) }
        timeline.startState?.let { tx.setTag("start_state", it.tag) }
        timeline.endState?.let { tx.setTag("end_state", it.tag) }
        timeline.mostly()?.let { tx.setTag("mostly", it.tag) }
        tx.setTag("end_power_save", power().isPowerSaveMode.toString())
        tx.setTag("end_device_idle", power().isDeviceIdleMode.toString())
        thermal()?.let { tx.setTag("thermal", it) }

        tx.setMeasurement("ad_check.progress", progress.toDouble())
        tx.setMeasurement("ad_check.cpu_ms", timeline.cpuMs, MILLISECOND)
        tx.setMeasurement("ad_check.screen_off_ms", timeline.screenOffMs, MILLISECOND)
        if (timeline.wallMs > 0) {
            tx.setMeasurement("ad_check.cpu_ratio", timeline.cpuMs.toDouble() / timeline.wallMs)
        }
        for (state in CheckTimeline.State.entries) {
            val t = timeline.totals(state)
            if (t.wallMs == 0L) continue
            tx.setMeasurement("ad_check.${state.tag}_ms", t.wallMs, MILLISECOND)
            timeline.cpuRatio(state)?.let { tx.setMeasurement("ad_check.${state.tag}_cpu_ratio", it) }
            timeline.speed(state, durationSec)?.let { tx.setMeasurement("ad_check.${state.tag}_speed", it) }
        }
        if (queuedAt != null) {
            tx.setMeasurement("ad_check.queue_ms", System.currentTimeMillis() - queuedAt, MILLISECOND)
        }
        error?.let { tx.throwable = it }
        tx.finish(outcome.status)
    }

    /** How a run of a check ended. */
    enum class Outcome(val tag: String, val status: SpanStatus) {
        DONE("done", SpanStatus.OK),

        /** Stopped by the system (constraints, quota, time limit); it resumes later. */
        STOPPED("stopped", SpanStatus.ABORTED),

        /** Made way for a check the user asked for; it resumes later. */
        PREEMPTED("preempted", SpanStatus.CANCELLED),

        /** The user cancelled it. */
        CANCELLED("cancelled", SpanStatus.CANCELLED),
        FAILED("failed", SpanStatus.INTERNAL_ERROR),
        OUT_OF_MEMORY("out_of_memory", SpanStatus.RESOURCE_EXHAUSTED),

        /** Anything else that escaped the worker. */
        ERROR("error", SpanStatus.UNKNOWN_ERROR),
    }

    private fun power() = context.getSystemService(PowerManager::class.java)

    private fun charging() = context.getSystemService(BatteryManager::class.java)?.isCharging == true

    private fun processState(): CheckTimeline.State {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return when (info.importance) {
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE,
            -> CheckTimeline.State.VISIBLE
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE,
            -> CheckTimeline.State.FOREGROUND_SERVICE
            else -> CheckTimeline.State.BACKGROUND
        }
    }

    private fun standbyBucket(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        val bucket = context.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket ?: return null
        return when (bucket) {
            UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "active"
            UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "working_set"
            UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "frequent"
            UsageStatsManager.STANDBY_BUCKET_RARE -> "rare"
            UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "restricted"
            else -> bucket.toString()
        }
    }

    private fun thermal(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return when (power().currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "none"
            PowerManager.THERMAL_STATUS_LIGHT -> "light"
            PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
            else -> "unknown"
        }
    }

    companion object {
        const val NAME = "ad.check"
        private val MILLISECOND = MeasurementUnit.Duration.MILLISECOND

        fun stopReasonName(reason: Int): String = when (reason) {
            WorkInfo.STOP_REASON_CANCELLED_BY_APP -> "cancelled_by_app"
            WorkInfo.STOP_REASON_PREEMPT -> "preempt"
            WorkInfo.STOP_REASON_TIMEOUT -> "timeout"
            WorkInfo.STOP_REASON_DEVICE_STATE -> "device_state"
            WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> "battery_not_low"
            WorkInfo.STOP_REASON_CONSTRAINT_CHARGING -> "charging"
            WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> "connectivity"
            WorkInfo.STOP_REASON_CONSTRAINT_DEVICE_IDLE -> "device_idle"
            WorkInfo.STOP_REASON_CONSTRAINT_STORAGE_NOT_LOW -> "storage_not_low"
            WorkInfo.STOP_REASON_QUOTA -> "quota"
            WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION -> "background_restriction"
            WorkInfo.STOP_REASON_APP_STANDBY -> "app_standby"
            WorkInfo.STOP_REASON_USER -> "user"
            WorkInfo.STOP_REASON_SYSTEM_PROCESSING -> "system_processing"
            WorkInfo.STOP_REASON_ESTIMATED_APP_LAUNCH_TIME_CHANGED -> "launch_time_changed"
            WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> "foreground_service_timeout"
            WorkInfo.STOP_REASON_UNKNOWN -> "unknown"
            WorkInfo.STOP_REASON_NOT_STOPPED -> "not_stopped"
            else -> reason.toString()
        }
    }
}

/**
 * Runs [block] as a child span `op` of this span, or just runs it when there is none. The span
 * is finished however [block] ends, a non-local return included.
 */
internal inline fun <T> ISpan?.child(op: String, block: () -> T): T {
    val span = this?.startChild(op) ?: return block()
    var status = SpanStatus.OK
    try {
        return block()
    } catch (e: CancellationException) {
        status = SpanStatus.CANCELLED
        throw e
    } catch (e: Throwable) {
        status = SpanStatus.INTERNAL_ERROR
        span.throwable = e
        throw e
    } finally {
        span.finish(status)
    }
}
