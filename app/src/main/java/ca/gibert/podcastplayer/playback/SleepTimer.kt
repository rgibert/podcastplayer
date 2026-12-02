package ca.gibert.podcastplayer.playback

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.media3.common.Player
import ca.gibert.podcastplayer.data.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

sealed interface SleepState {
    data object Off : SleepState
    data class Timed(val endsAtElapsed: Long) : SleepState
    data object EndOfEpisode : SleepState
}

/**
 * Sleep timer. Lives in the app container; the playback service attaches its
 * player while running. Fades volume out over the last 10 seconds, and a
 * shake (when enabled) adds 5 minutes.
 */
class SleepTimer(
    context: Context,
    private val settings: SettingsStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val _state = MutableStateFlow<SleepState>(SleepState.Off)
    val state: StateFlow<SleepState> = _state.asStateFlow()

    private var player: Player? = null
    private var job: Job? = null
    private var shakeRegistered = false

    fun attach(player: Player) {
        this.player = player
    }

    fun detach() {
        cancel()
        player = null
    }

    fun start(minutes: Int) = startAt(SystemClock.elapsedRealtime() + minutes * 60_000L)

    fun startEndOfEpisode() {
        job?.cancel()
        unregisterShake()
        restoreVolume()
        _state.value = SleepState.EndOfEpisode
    }

    fun extend(minutes: Int) {
        val s = _state.value
        if (s is SleepState.Timed) {
            restoreVolume()
            startAt(maxOf(s.endsAtElapsed, SystemClock.elapsedRealtime()) + minutes * 60_000L)
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        unregisterShake()
        restoreVolume()
        _state.value = SleepState.Off
    }

    /** Called by the service when an episode ends. True means "stop, don't advance". */
    fun consumeEndOfEpisode(): Boolean {
        if (_state.value != SleepState.EndOfEpisode) return false
        _state.value = SleepState.Off
        return true
    }

    private fun startAt(endsAt: Long) {
        job?.cancel()
        _state.value = SleepState.Timed(endsAt)
        job = scope.launch {
            if (settings.current().shakeToExtendSleep) registerShake()
            while (isActive) {
                val remaining = endsAt - SystemClock.elapsedRealtime()
                if (remaining <= 0) break
                if (remaining <= FADE_MS) player?.volume = (remaining.toFloat() / FADE_MS).coerceIn(0f, 1f)
                delay(if (remaining <= FADE_MS) 100 else minOf(1000L, remaining - FADE_MS + 1))
            }
            player?.pause()
            restoreVolume()
            unregisterShake()
            _state.value = SleepState.Off
        }
    }

    private fun restoreVolume() {
        player?.volume = 1f
    }

    private val shakeListener = object : SensorEventListener {
        private var lastShake = 0L
        override fun onSensorChanged(event: SensorEvent) {
            val (x, y, z) = Triple(event.values[0], event.values[1], event.values[2])
            val g = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
            val now = SystemClock.elapsedRealtime()
            if (g > SHAKE_G && now - lastShake > 2000) {
                lastShake = now
                extend(5)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun registerShake() {
        if (shakeRegistered) return
        val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        shakeRegistered = sensorManager.registerListener(shakeListener, accel, SensorManager.SENSOR_DELAY_UI)
    }

    private fun unregisterShake() {
        if (!shakeRegistered) return
        sensorManager?.unregisterListener(shakeListener)
        shakeRegistered = false
    }

    private companion object {
        const val FADE_MS = 10_000L
        const val SHAKE_G = 2.5f
    }
}
