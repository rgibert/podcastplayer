package ca.gibert.podcastplayer.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import ca.gibert.podcastplayer.data.db.AdSkipMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class ThemeMode { DARK, LIGHT, SYSTEM }

/** Screen type. AUTO turns E Ink mode on for known E Ink readers. */
enum class DisplayMode { AUTO, STANDARD, EINK }

enum class AutoDelete(val afterMs: Long?) {
    OFF(null),
    IMMEDIATELY(0L),
    AFTER_24H(24L * 60 * 60 * 1000),
    AFTER_7D(7L * 24 * 60 * 60 * 1000),
}

/** [TOGGLE_PLAYED] marks an episode played, or unplayed when it already is. */
enum class SwipeAction { NONE, PLAY_NEXT, PLAY_LAST, TOGGLE_PLAYED, DOWNLOAD }

/** MANUAL is the custom order set by dragging tiles (stored in the `library_order` table). */
enum class LibrarySort { NAME, DATE_ADDED, LATEST_EPISODE, MANUAL }

/** Size of the artwork tiles on the Podcasts grid. LARGE is the original size. */
enum class LibraryGridSize { SMALL, MEDIUM, LARGE }

data class PlaybackEffects(
    val speed: Float = 1.0f,
    val trimSilence: Boolean = false,
    val volumeBoost: Boolean = false,
)

data class AppSettings(
    val theme: ThemeMode = ThemeMode.DARK,
    val display: DisplayMode = DisplayMode.AUTO,
    val skipBackSec: Int = 10,
    val skipForwardSec: Int = 45,
    val effects: PlaybackEffects = PlaybackEffects(),
    val playedThresholdSec: Int = 30,
    val autoPlayQueue: Boolean = true,
    val shakeToExtendSleep: Boolean = true,
    val wifiOnlyDownloads: Boolean = true,
    val chargingOnlyDownloads: Boolean = false,
    val downloadQueued: Boolean = true,
    val autoDelete: AutoDelete = AutoDelete.OFF,
    val refreshIntervalHours: Int = 3,
    val newEpisodeNotifications: Boolean = true,
    val swipeStartToEnd: SwipeAction = SwipeAction.PLAY_LAST,
    val swipeEndToStart: SwipeAction = SwipeAction.TOGGLE_PLAYED,
    val librarySort: LibrarySort = LibrarySort.LATEST_EPISODE,
    val libraryGridSize: LibraryGridSize = LibraryGridSize.LARGE,
    val lastEpisodeId: Long? = null,
    /** Commercial skipping for podcasts set to Default. Never [AdSkipMode.DEFAULT]. */
    val adSkipMode: AdSkipMode = AdSkipMode.OFF,
)

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsStore(context: Context) {

    private val store = context.applicationContext.settingsDataStore

    val settings: Flow<AppSettings> = store.data.map { it.toSettings() }

    suspend fun current(): AppSettings = settings.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs ->
            val next = transform(prefs.toSettings())
            prefs[THEME] = next.theme.name
            prefs[DISPLAY] = next.display.name
            prefs[SKIP_BACK] = next.skipBackSec
            prefs[SKIP_FORWARD] = next.skipForwardSec
            prefs[SPEED] = next.effects.speed
            prefs[TRIM] = next.effects.trimSilence
            prefs[BOOST] = next.effects.volumeBoost
            prefs[PLAYED_THRESHOLD] = next.playedThresholdSec
            prefs[AUTOPLAY] = next.autoPlayQueue
            prefs[SHAKE] = next.shakeToExtendSleep
            prefs[WIFI_ONLY] = next.wifiOnlyDownloads
            prefs[CHARGING_ONLY] = next.chargingOnlyDownloads
            prefs[DOWNLOAD_QUEUED] = next.downloadQueued
            prefs[AUTO_DELETE] = next.autoDelete.name
            prefs[REFRESH_HOURS] = next.refreshIntervalHours
            prefs[NOTIFY] = next.newEpisodeNotifications
            prefs[SWIPE_START] = next.swipeStartToEnd.name
            prefs[SWIPE_END] = next.swipeEndToStart.name
            prefs[LIBRARY_SORT] = next.librarySort.name
            prefs[LIBRARY_GRID_SIZE] = next.libraryGridSize.name
            prefs[AD_SKIP] = next.adSkipMode.name
            if (next.lastEpisodeId != null) prefs[LAST_EPISODE] = next.lastEpisodeId else prefs.remove(LAST_EPISODE)
        }
    }

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            theme = enumOr(this[THEME], d.theme),
            display = enumOr(this[DISPLAY], d.display),
            skipBackSec = this[SKIP_BACK] ?: d.skipBackSec,
            skipForwardSec = this[SKIP_FORWARD] ?: d.skipForwardSec,
            effects = PlaybackEffects(
                speed = this[SPEED] ?: d.effects.speed,
                trimSilence = this[TRIM] ?: d.effects.trimSilence,
                volumeBoost = this[BOOST] ?: d.effects.volumeBoost,
            ),
            playedThresholdSec = this[PLAYED_THRESHOLD] ?: d.playedThresholdSec,
            autoPlayQueue = this[AUTOPLAY] ?: d.autoPlayQueue,
            shakeToExtendSleep = this[SHAKE] ?: d.shakeToExtendSleep,
            wifiOnlyDownloads = this[WIFI_ONLY] ?: d.wifiOnlyDownloads,
            chargingOnlyDownloads = this[CHARGING_ONLY] ?: d.chargingOnlyDownloads,
            downloadQueued = this[DOWNLOAD_QUEUED] ?: d.downloadQueued,
            autoDelete = enumOr(this[AUTO_DELETE], d.autoDelete),
            refreshIntervalHours = this[REFRESH_HOURS] ?: d.refreshIntervalHours,
            newEpisodeNotifications = this[NOTIFY] ?: d.newEpisodeNotifications,
            swipeStartToEnd = swipeOr(this[SWIPE_START], d.swipeStartToEnd),
            swipeEndToStart = swipeOr(this[SWIPE_END], d.swipeEndToStart),
            librarySort = enumOr(this[LIBRARY_SORT], d.librarySort),
            libraryGridSize = enumOr(this[LIBRARY_GRID_SIZE], legacyGridSize(this[LEGACY_LIBRARY_GRID_SIZE]) ?: d.libraryGridSize),
            lastEpisodeId = this[LAST_EPISODE],
            adSkipMode = enumOr(this[AD_SKIP], d.adSkipMode).takeIf { it != AdSkipMode.DEFAULT } ?: AdSkipMode.OFF,
        )
    }

    /**
     * Sizes were rescaled: the old MEDIUM is the new LARGE and the old LARGE was dropped,
     * so values saved under the old key are mapped to keep the grid looking the same.
     */
    private fun legacyGridSize(name: String?): LibraryGridSize? = when (name) {
        "SMALL" -> LibraryGridSize.SMALL
        "MEDIUM", "LARGE" -> LibraryGridSize.LARGE
        else -> null
    }

    /** "ARCHIVE" was saved before archived was merged into played. */
    private fun swipeOr(name: String?, default: SwipeAction): SwipeAction =
        if (name == "ARCHIVE") SwipeAction.TOGGLE_PLAYED else enumOr(name, default)

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    private companion object {
        val THEME = stringPreferencesKey("theme")
        val DISPLAY = stringPreferencesKey("display")
        val SKIP_BACK = intPreferencesKey("skip_back_sec")
        val SKIP_FORWARD = intPreferencesKey("skip_forward_sec")
        val SPEED = floatPreferencesKey("speed")
        val TRIM = booleanPreferencesKey("trim_silence")
        val BOOST = booleanPreferencesKey("volume_boost")
        val PLAYED_THRESHOLD = intPreferencesKey("played_threshold_sec")
        val AUTOPLAY = booleanPreferencesKey("autoplay_queue")
        val SHAKE = booleanPreferencesKey("shake_extend_sleep")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only_downloads")
        val CHARGING_ONLY = booleanPreferencesKey("charging_only_downloads")
        val DOWNLOAD_QUEUED = booleanPreferencesKey("download_queued")
        val AUTO_DELETE = stringPreferencesKey("auto_delete")
        val REFRESH_HOURS = intPreferencesKey("refresh_hours")
        val NOTIFY = booleanPreferencesKey("notify_new_episodes")
        val SWIPE_START = stringPreferencesKey("swipe_start_to_end")
        val SWIPE_END = stringPreferencesKey("swipe_end_to_start")
        val LIBRARY_SORT = stringPreferencesKey("library_sort")
        val LEGACY_LIBRARY_GRID_SIZE = stringPreferencesKey("library_grid_size")
        val LIBRARY_GRID_SIZE = stringPreferencesKey("library_grid_size_v2")
        val LAST_EPISODE = longPreferencesKey("last_episode_id")
        val AD_SKIP = stringPreferencesKey("ad_skip_mode")
    }
}

/**
 * Sentry toggles live in SharedPreferences because they are read synchronously
 * in Application.onCreate, before anything else runs.
 */
class PrivacyPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("privacy", Context.MODE_PRIVATE)

    var crashReporting: Boolean
        get() = prefs.getBoolean(KEY_CRASH, true)
        set(value) = prefs.edit().putBoolean(KEY_CRASH, value).apply()

    var performanceMonitoring: Boolean
        get() = prefs.getBoolean(KEY_PERF, true)
        set(value) = prefs.edit().putBoolean(KEY_PERF, value).apply()

    private companion object {
        const val KEY_CRASH = "sentry_crash_reporting"
        const val KEY_PERF = "sentry_performance"
    }
}
