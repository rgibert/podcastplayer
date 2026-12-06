package ca.gibert.podcastplayer.sync

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

enum class SyncProviderType { NONE, GPODDER, NEXTCLOUD }

/** Everything the backup and sync settings screen shows. */
data class SyncStatus(
    val provider: SyncProviderType = SyncProviderType.NONE,
    val serverUrl: String = "",
    val username: String = "",
    val lastSyncAt: Long? = null,
    val lastSyncError: String? = null,
    val backupUri: String? = null,
    /** Display name of the backup file, saved when it's chosen so it doesn't depend on the provider answering later. */
    val backupName: String? = null,
    val autoBackup: Boolean = false,
    val lastBackupAt: Long? = null,
    val lastBackupError: String? = null,
)

/** Credentials and connection details for one sync service. */
data class SyncAccount(
    val provider: SyncProviderType,
    val serverUrl: String,
    val username: String,
    val password: String,
    val deviceId: String,
)

/**
 * Backup and sync settings. SharedPreferences rather than DataStore because the playback
 * service checks [isSyncEnabled] on every save and needs a synchronous answer.
 * The app sets `allowBackup="false"`, so the password never leaves the device this way.
 */
class SyncPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("sync", Context.MODE_PRIVATE)

    private val _status = MutableStateFlow(read())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    // Held in a field: SharedPreferences keeps listeners in a weak map.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> _status.value = read() }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    /**
     * Writes and refreshes [status] straight away, so a screen reading it sees the change on
     * its next frame rather than whenever the change listener gets round to it.
     */
    private fun update(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        _status.value = read()
    }

    val isSyncEnabled: Boolean get() = provider != SyncProviderType.NONE

    val provider: SyncProviderType
        get() = prefs.getString(KEY_PROVIDER, null)
            ?.let { runCatching { SyncProviderType.valueOf(it) }.getOrNull() }
            ?: SyncProviderType.NONE

    fun account(): SyncAccount? {
        val type = provider
        if (type == SyncProviderType.NONE) return null
        return SyncAccount(
            provider = type,
            serverUrl = prefs.getString(KEY_SERVER, "").orEmpty(),
            username = prefs.getString(KEY_USER, "").orEmpty(),
            password = prefs.getString(KEY_PASSWORD, "").orEmpty(),
            deviceId = deviceId(),
        )
    }

    /** Stable per-install gPodder device id, e.g. `podcastplayer-1a2b3c4d`. */
    fun deviceId(): String =
        prefs.getString(KEY_DEVICE_ID, null) ?: ("podcastplayer-" + UUID.randomUUID().toString().take(8)).also {
            update { putString(KEY_DEVICE_ID, it) }
        }

    /** Saves a verified account and resets sync progress, so the next run is a full first sync. */
    fun signIn(provider: SyncProviderType, serverUrl: String, username: String, password: String) {
        update {
            putString(KEY_PROVIDER, provider.name)
            putString(KEY_SERVER, serverUrl)
            putString(KEY_USER, username)
            putString(KEY_PASSWORD, password)
            remove(KEY_SUBS_SINCE)
            remove(KEY_ACTIONS_SINCE)
            remove(KEY_DEVICE_REGISTERED)
            remove(KEY_LAST_SYNC)
            remove(KEY_LAST_SYNC_ERROR)
        }
    }

    fun signOut() {
        update {
            remove(KEY_PROVIDER)
            remove(KEY_SERVER)
            remove(KEY_USER)
            remove(KEY_PASSWORD)
            remove(KEY_SUBS_SINCE)
            remove(KEY_ACTIONS_SINCE)
            remove(KEY_DEVICE_REGISTERED)
            remove(KEY_LAST_SYNC)
            remove(KEY_LAST_SYNC_ERROR)
        }
    }

    /** gPodder `since` values: server timestamps in seconds, 0 before the first sync. */
    var subscriptionsSince: Long
        get() = prefs.getLong(KEY_SUBS_SINCE, 0)
        set(value) = update { putLong(KEY_SUBS_SINCE, value) }

    var actionsSince: Long
        get() = prefs.getLong(KEY_ACTIONS_SINCE, 0)
        set(value) = update { putLong(KEY_ACTIONS_SINCE, value) }

    var deviceRegistered: Boolean
        get() = prefs.getBoolean(KEY_DEVICE_REGISTERED, false)
        set(value) = update { putBoolean(KEY_DEVICE_REGISTERED, value) }

    fun recordSync(at: Long, error: String?) {
        update {
            if (error == null) putLong(KEY_LAST_SYNC, at).remove(KEY_LAST_SYNC_ERROR) else putString(KEY_LAST_SYNC_ERROR, error)
        }
    }

    // ---- Backup file ----

    val backupUri: String?
        get() = prefs.getString(KEY_BACKUP_URI, null)

    val backupName: String?
        get() = prefs.getString(KEY_BACKUP_NAME, null)

    /** Sets (or with null, clears) the backup file and its display name together. */
    fun setBackupFile(uri: String?, name: String?) {
        update {
            if (uri == null) remove(KEY_BACKUP_URI) else putString(KEY_BACKUP_URI, uri)
            if (uri == null || name == null) remove(KEY_BACKUP_NAME) else putString(KEY_BACKUP_NAME, name)
        }
    }

    /** Updates the stored display name, e.g. when the provider renamed the file on creation. */
    fun updateBackupName(name: String) {
        if (name != backupName) update { putString(KEY_BACKUP_NAME, name) }
    }

    var autoBackup: Boolean
        get() = prefs.getBoolean(KEY_AUTO_BACKUP, false)
        set(value) = update { putBoolean(KEY_AUTO_BACKUP, value) }

    fun recordBackup(at: Long, error: String?) {
        update {
            if (error == null) putLong(KEY_LAST_BACKUP, at).remove(KEY_LAST_BACKUP_ERROR) else putString(KEY_LAST_BACKUP_ERROR, error)
        }
    }

    private fun read() = SyncStatus(
        provider = provider,
        serverUrl = prefs.getString(KEY_SERVER, "").orEmpty(),
        username = prefs.getString(KEY_USER, "").orEmpty(),
        lastSyncAt = prefs.getLong(KEY_LAST_SYNC, 0).takeIf { it > 0 },
        lastSyncError = prefs.getString(KEY_LAST_SYNC_ERROR, null),
        backupUri = prefs.getString(KEY_BACKUP_URI, null),
        backupName = prefs.getString(KEY_BACKUP_NAME, null),
        autoBackup = prefs.getBoolean(KEY_AUTO_BACKUP, false),
        lastBackupAt = prefs.getLong(KEY_LAST_BACKUP, 0).takeIf { it > 0 },
        lastBackupError = prefs.getString(KEY_LAST_BACKUP_ERROR, null),
    )

    private companion object {
        const val KEY_PROVIDER = "provider"
        const val KEY_SERVER = "server_url"
        const val KEY_USER = "username"
        const val KEY_PASSWORD = "password"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_DEVICE_REGISTERED = "device_registered"
        const val KEY_SUBS_SINCE = "subscriptions_since"
        const val KEY_ACTIONS_SINCE = "actions_since"
        const val KEY_LAST_SYNC = "last_sync_at"
        const val KEY_LAST_SYNC_ERROR = "last_sync_error"
        const val KEY_BACKUP_URI = "backup_uri"
        const val KEY_BACKUP_NAME = "backup_name"
        const val KEY_AUTO_BACKUP = "auto_backup"
        const val KEY_LAST_BACKUP = "last_backup_at"
        const val KEY_LAST_BACKUP_ERROR = "last_backup_error"
    }
}
