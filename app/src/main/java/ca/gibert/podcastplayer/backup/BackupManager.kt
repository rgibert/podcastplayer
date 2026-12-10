package ca.gibert.podcastplayer.backup

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.room.withTransaction
import ca.gibert.podcastplayer.adskip.AdSkipRepository
import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.EpisodeEntity
import ca.gibert.podcastplayer.data.db.FolderEntity
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.db.PodcastFolderEntity
import ca.gibert.podcastplayer.data.repo.PodcastRepository
import ca.gibert.podcastplayer.data.settings.LibrarySort
import ca.gibert.podcastplayer.data.settings.SettingsStore
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.sync.SyncPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

data class RestoreFailure(val feedUrl: String, val title: String?, val reason: String)

data class RestoreResult(
    val subscribed: Int,
    val episodesUpdated: Int,
    val failed: List<RestoreFailure>,
)

/**
 * Phase A backup: a JSON snapshot of subscriptions, folders, episode state (played and
 * progress), the library's sort and custom order and the global playback effects, written to a file the user picked with the system file picker.
 */
class BackupManager(
    private val context: Context,
    private val db: AppDatabase,
    private val podcasts: PodcastRepository,
    private val prefs: SyncPrefs,
    private val settings: SettingsStore,
    private val adSkip: AdSkipRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val writeLock = Mutex()

    suspend fun snapshot(): BackupFile {
        val podcastDao = db.podcastDao()
        val all = podcastDao.getAll()
        val feedById = all.associate { it.id to it.feedUrl }
        val folderMembers = db.folderDao().allMemberships().groupBy({ it.folderId }, { feedById[it.podcastId] })
        // Played or in-progress episodes, and those with a YouTube link of their own.
        val touched = (db.episodeDao().touched() + db.episodeDao().withYouTubeLink()).distinctBy { it.id }
        val folders = db.folderDao().getAll()
        val folderNames = folders.associate { it.id to it.name }
        val order = db.libraryOrderDao().getAll()
        val appSettings = settings.current()

        return BackupFile(
            createdAt = Instant.ofEpochMilli(clock()).toString(),
            subscriptions = all.sortedBy { it.title.lowercase() }.map { p ->
                BackupPodcast(
                    feedUrl = p.feedUrl,
                    title = p.title,
                    subscribedAt = p.subscribedAt,
                    settings = podcastDao.getSettings(p.id)?.let(BackupPodcastSettings::from),
                )
            },
            folders = folders.map { f ->
                BackupFolder(f.name, f.color, folderMembers[f.id].orEmpty().filterNotNull())
            },
            episodes = touched.mapNotNull { e -> feedById[e.podcastId]?.let { BackupEpisode.from(e, it) } },
            adSkipMode = appSettings.adSkipMode,
            adCatalog = adSkip.catalogForBackup().map(BackupAd::from),
            library = BackupLibrary(
                sort = appSettings.librarySort,
                podcastOrder = order.mapNotNull { o ->
                    keyId(o.itemKey, 'p')?.let(feedById::get)?.let { it to o.position }
                }.toMap(),
                folderOrder = order.mapNotNull { o ->
                    keyId(o.itemKey, 'f')?.let(folderNames::get)?.let { it to o.position }
                }.toMap(),
            ),
            playback = BackupPlaybackEffects.from(appSettings.effects),
        )
    }

    /** The id in a library tile key such as `p12` or `f3`, if it has the given prefix. */
    private fun keyId(key: String, prefix: Char): Long? =
        key.takeIf { it.firstOrNull() == prefix }?.drop(1)?.toLongOrNull()

    /** Writes a backup to the chosen file, if one is set. Records success or the error for the settings screen. */
    suspend fun backupNow(): Boolean {
        val uri = prefs.backupUri?.let(Uri::parse) ?: return false
        return writeLock.withLock {
            try {
                write(uri)
                prefs.recordBackup(clock(), null)
                // Providers can rename a new file (e.g. "backup (1).json") or only report the name
                // once it has content, so refresh the stored name after a successful write.
                displayName(uri)?.let(prefs::updateBackupName)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "backup", network = false)
                prefs.recordBackup(clock(), userMessage(e))
                throw e
            }
        }
    }

    private suspend fun write(uri: Uri) {
        val text = BackupCodec.encode(snapshot())
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            // "wt" truncates, so a smaller backup doesn't leave the tail of an older one behind.
            // Some providers only accept "w" (which they treat as a full rewrite).
            val out = try {
                resolver.openOutputStream(uri, "wt")
            } catch (e: IllegalArgumentException) {
                resolver.openOutputStream(uri, "w")
            } catch (e: java.io.FileNotFoundException) {
                if (e.message?.contains("mode", ignoreCase = true) == true) resolver.openOutputStream(uri, "w") else throw e
            }
            out?.use { it.write(text.toByteArray()) } ?: error("Couldn't open the backup file")
        }
    }

    /** Display name of a document as its provider reports it, or null if it won't say. */
    suspend fun displayName(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /**
     * Merges a backup into the library; nothing local is deleted. Missing subscriptions are
     * subscribed (and synced, if sync is on); episode state is restored without being synced,
     * so an old backup can't overwrite newer progress on the server.
     */
    suspend fun restore(input: InputStream, onProgress: (Int, Int) -> Unit = { _, _ -> }): RestoreResult {
        val file = withContext(Dispatchers.IO) { BackupCodec.decode(input.bufferedReader().readText()) }

        // 1. Subscriptions.
        val missing = file.subscriptions.filter { podcasts.findByFeedUrl(it.feedUrl) == null }
        val done = AtomicInteger(0)
        onProgress(0, missing.size)
        val gate = Semaphore(4)
        val failures = coroutineScope {
            missing.map { p ->
                async {
                    gate.withPermit {
                        try {
                            val id = podcasts.subscribe(p.feedUrl, p.title.ifBlank { null })
                            p.settings?.let { db.podcastDao().upsertSettings(it.toEntity(id)) }
                            null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ErrorReports.handled(e, "backup_restore", url = p.feedUrl)
                            RestoreFailure(p.feedUrl, p.title.ifBlank { null }, e.message ?: e.javaClass.simpleName)
                        } finally {
                            onProgress(done.incrementAndGet(), missing.size)
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }

        // 2. Episode state and folders, against what is now subscribed.
        val podcastIds = HashMap<String, Long?>()
        suspend fun podcastId(feedUrl: String): Long? =
            podcastIds.getOrPut(feedUrl) { podcasts.findByFeedUrl(feedUrl)?.id }

        suspend fun find(feedUrl: String, guid: String, enclosureUrl: String): EpisodeEntity? {
            val pid = podcastId(feedUrl) ?: return null
            return db.episodeDao().byGuid(pid, guid)
                ?: enclosureUrl.takeIf { it.isNotBlank() }?.let { db.episodeDao().byEnclosure(pid, it) }
        }

        var updated = 0
        var restoreCustomSort = false
        db.withTransaction {
            // Per-show settings (speed and the rest) for shows that were already subscribed;
            // newly subscribed ones got theirs above.
            val podcastDao = db.podcastDao()
            for (p in file.subscriptions) {
                if (p in missing) continue
                val pid = podcastId(p.feedUrl) ?: continue
                BackupCodec.restoredSettings(podcastDao.getSettings(pid), p.settings, pid)
                    ?.let { podcastDao.upsertSettings(it) }
            }

            for (b in file.episodes) {
                val local = find(b.feedUrl, b.guid, b.enclosureUrl) ?: continue
                BackupCodec.restoredYouTubeLink(local, b)?.let { (videoId, source) ->
                    db.episodeDao().setYouTubeLink(local.id, videoId, source)
                }
                // Entries that are only there for their YouTube link carry no state to restore.
                val hasState = b.playedState != PlayedState.UNPLAYED || b.positionMs > 0 || b.archived || b.changedAt > 0
                if (!hasState) continue
                val takeState = BackupCodec.backupWins(local, b)
                // An old backup's archived episode is played, whichever side changed it last.
                val archivedUnplayed = b.archived && local.playedState != PlayedState.PLAYED
                if (!takeState && !archivedUnplayed) continue
                val state = if (b.archived) PlayedState.PLAYED else b.playedState
                if (takeState) {
                    db.episodeDao().restoreState(
                        id = local.id,
                        state = state,
                        positionMs = if (state == PlayedState.IN_PROGRESS) b.positionMs else 0,
                        lastPlayedAt = b.lastPlayedAt,
                        playedAt = if (state == PlayedState.PLAYED) b.playedAt ?: b.changedAt.takeIf { it > 0 } ?: clock() else b.playedAt,
                    )
                } else {
                    db.episodeDao().markPlayed(listOf(local.id), b.playedAt ?: clock())
                }
                updated++
            }

            val folderDao = db.folderDao()
            for (f in file.folders) {
                val members = f.feedUrls.mapNotNull { podcastId(it) }
                if (members.isEmpty()) continue
                val folderId = folderDao.byName(f.name)?.id
                    ?: folderDao.insert(FolderEntity(name = f.name, color = f.color, createdAt = clock()))
                folderDao.setMemberships(members.map { PodcastFolderEntity(it, folderId) })
            }

            // Custom order: only onto a library that has none of its own (a new install, or
            // one never dragged), so a restore never undoes local reordering.
            val lib = file.library
            if (lib?.sort == LibrarySort.MANUAL && db.libraryOrderDao().getAll().isEmpty()) {
                val ids = HashMap<String, Long>()
                for (feedUrl in lib.podcastOrder.keys) podcastId(feedUrl)?.let { ids[feedUrl] = it }
                val folderIds = folderDao.getAll().associate { it.name.lowercase() to it.id }
                db.libraryOrderDao().upsertAll(BackupCodec.restoredOrder(lib, ids, folderIds))
                restoreCustomSort = true
            }
        }
        settings.update { s ->
            val effects = BackupCodec.restoredEffects(s.effects, file.playback) ?: s.effects
            s.copy(effects = effects, librarySort = if (restoreCustomSort) LibrarySort.MANUAL else s.librarySort)
        }

        // Global Skip ads: only onto an install still on the default (Off), so a restore never
        // undoes a local choice.
        val adSkipMode = file.adSkipMode?.takeIf { it != AdSkipMode.DEFAULT && it != AdSkipMode.OFF }
        if (adSkipMode != null) settings.update { if (it.adSkipMode == AdSkipMode.OFF) it.copy(adSkipMode = adSkipMode) else it }

        // Ad catalog: merged, never replacing what's here; new ads are searched for in downloads.
        if (file.adCatalog.isNotEmpty()) {
            try {
                adSkip.mergeCatalog(file.adCatalog.mapNotNull { runCatching { it.toEntity() }.getOrNull() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "backup_restore", network = false, tags = mapOf("part" to "ad_catalog"))
            }
        }

        return RestoreResult(subscribed = missing.size - failures.size, episodesUpdated = updated, failed = failures)
    }

    companion object {
        fun userMessage(e: Throwable): String = when (e) {
            is SecurityException -> "No longer allowed to write the backup file. Choose it again."
            is java.io.FileNotFoundException -> "The backup file was moved or deleted. Choose it again."
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}
