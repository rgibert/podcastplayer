package ca.gibert.podcastplayer.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import io.sentry.android.sqlite.SentrySupportSQLiteOpenHelper

@Database(
    entities = [
        PodcastEntity::class,
        PodcastSettingsEntity::class,
        EpisodeEntity::class,
        DownloadEntity::class,
        QueueItemEntity::class,
        FolderEntity::class,
        PodcastFolderEntity::class,
        PendingEpisodeAction::class,
        PendingSubscriptionChange::class,
        LibraryOrderEntity::class,
        EpisodeSegmentEntity::class,
        EpisodeFingerprintEntity::class,
        AdCatalogEntity::class,
        AdCheckEntity::class,
    ],
    version = 14,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun podcastDao(): PodcastDao
    abstract fun episodeDao(): EpisodeDao
    abstract fun downloadDao(): DownloadDao
    abstract fun queueDao(): QueueDao
    abstract fun folderDao(): FolderDao
    abstract fun syncDao(): SyncDao
    abstract fun libraryOrderDao(): LibraryOrderDao
    abstract fun adSkipDao(): AdSkipDao

    companion object {
        /** v2: per-podcast "show archived episodes" toggle. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE podcast_settings ADD COLUMN showArchived INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v3: folders for grouping podcasts in the library. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `folders` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `color` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `podcast_folders` (" +
                        "`podcastId` INTEGER NOT NULL, `folderId` INTEGER NOT NULL, PRIMARY KEY(`podcastId`), " +
                        "FOREIGN KEY(`podcastId`) REFERENCES `podcasts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                        "FOREIGN KEY(`folderId`) REFERENCES `folders`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_podcast_folders_folderId` ON `podcast_folders` (`folderId`)",
                )
            }
        }

        /** v4: outbox tables for the optional gPodder sync. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sync_episode_actions` (" +
                        "`podcastUrl` TEXT NOT NULL, `episodeUrl` TEXT NOT NULL, `guid` TEXT, " +
                        "`action` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, `startedSec` INTEGER, " +
                        "`positionSec` INTEGER, `totalSec` INTEGER, PRIMARY KEY(`podcastUrl`, `episodeUrl`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sync_subscription_changes` (" +
                        "`feedUrl` TEXT NOT NULL, `subscribed` INTEGER NOT NULL, " +
                        "`timestamp` INTEGER NOT NULL, PRIMARY KEY(`feedUrl`))",
                )
            }
        }

        /** v5: custom (drag to reorder) order of library tiles. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `library_order` (" +
                        "`itemKey` TEXT NOT NULL, `position` INTEGER NOT NULL, PRIMARY KEY(`itemKey`))",
                )
            }
        }

        /** v6: episode and season numbers from the feed. Filled in on the next refresh. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episodes ADD COLUMN episodeNumber INTEGER")
                db.execSQL("ALTER TABLE episodes ADD COLUMN seasonNumber INTEGER")
            }
        }

        /** v7: per-podcast auto-archive title regex. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE podcast_settings ADD COLUMN autoArchiveRegex TEXT")
            }
        }

        /**
         * v8: commercial skipping (per-podcast mode, chapters URL, detected segments, fingerprints).
         *
         * Steps already done are skipped: test builds of the ad-skip branch used versions 6–8 for
         * ad skipping and the catalog while main used them for episode numbers and auto-archive,
         * so a test install's database can have any mix of them.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureMainColumns(db)
                createAdSkip(db)
            }
        }

        /** v9: catalog of known ads, matched across podcasts. Steps already done are skipped. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureMainColumns(db)
                createAdSkip(db)
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ad_catalog` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `version` INTEGER NOT NULL, " +
                        "`hashes` BLOB NOT NULL, `lengthMs` INTEGER NOT NULL, `rejected` INTEGER NOT NULL, " +
                        "`sourcePodcastId` INTEGER, `firstSeenAt` INTEGER NOT NULL, `lastSeenAt` INTEGER NOT NULL, " +
                        "`matchCount` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ad_catalog_lastSeenAt` ON `ad_catalog` (`lastSeenAt`)")
            }
        }

        /**
         * v10: queue of ad checks, with partial fingerprints so interrupted checks resume; the
         * order downloads were queued in, for the download runners.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ad_checks` (" +
                        "`episodeId` INTEGER NOT NULL, `state` TEXT NOT NULL, `manual` INTEGER NOT NULL, " +
                        "`requestedAt` INTEGER NOT NULL, `progress` REAL NOT NULL, `error` TEXT, " +
                        "`partialHashes` BLOB, `partialFileSize` INTEGER, PRIMARY KEY(`episodeId`), " +
                        "FOREIGN KEY(`episodeId`) REFERENCES `episodes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                addColumnIfMissing(db, "downloads", "queuedAt", "INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v11: YouTube videos for episodes (feed link, user link, channel match) and per-podcast channels. */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "episodes", "link", "TEXT")
                addColumnIfMissing(db, "episodes", "youtubeVideoId", "TEXT")
                addColumnIfMissing(db, "episodes", "youtubeLinkSource", "TEXT")
                addColumnIfMissing(db, "podcast_settings", "youtubeChannelId", "TEXT")
                addColumnIfMissing(db, "podcast_settings", "youtubeChannelTitle", "TEXT")
            }
        }

        /**
         * v12: archived merged into played. Archived episodes become played (keeping when they were
         * played, else when they were last touched), then the `archived` column is dropped by
         * rebuilding the table (SQLite before 3.35 has no DROP COLUMN). Foreign keys are off while
         * migrating, so dropping the old table doesn't cascade to downloads, Up Next and the rest.
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE episodes SET playedState = 'PLAYED', positionMs = 0, " +
                        "playedAt = COALESCE(playedAt, lastPlayedAt, CAST(strftime('%s', 'now') AS INTEGER) * 1000) " +
                        "WHERE archived = 1 AND playedState != 'PLAYED'",
                )
                db.execSQL("DELETE FROM queue WHERE episodeId IN (SELECT id FROM episodes WHERE archived = 1)")
                db.execSQL(
                    "CREATE TABLE `episodes_new` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `podcastId` INTEGER NOT NULL, " +
                        "`guid` TEXT NOT NULL, `title` TEXT NOT NULL, `description` TEXT, `pubDate` INTEGER NOT NULL, " +
                        "`durationSec` INTEGER, `enclosureUrl` TEXT NOT NULL, `enclosureType` TEXT, " +
                        "`enclosureLength` INTEGER, `imageUrl` TEXT, `playedState` TEXT NOT NULL, " +
                        "`positionMs` INTEGER NOT NULL, `lastPlayedAt` INTEGER, `playedAt` INTEGER, " +
                        "`episodeNumber` INTEGER, `seasonNumber` INTEGER, `chaptersUrl` TEXT, `link` TEXT, " +
                        "`youtubeVideoId` TEXT, `youtubeLinkSource` TEXT, " +
                        "FOREIGN KEY(`podcastId`) REFERENCES `podcasts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                val columns = "`id`, `podcastId`, `guid`, `title`, `description`, `pubDate`, `durationSec`, `enclosureUrl`, `enclosureType`, `enclosureLength`, `imageUrl`, `playedState`, `positionMs`, `lastPlayedAt`, `playedAt`, `episodeNumber`, `seasonNumber`, `chaptersUrl`, `link`, `youtubeVideoId`, `youtubeLinkSource`"
                db.execSQL("INSERT INTO `episodes_new` ($columns) SELECT $columns FROM `episodes`")
                db.execSQL("DROP TABLE `episodes`")
                db.execSQL("ALTER TABLE `episodes_new` RENAME TO `episodes`")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_episodes_podcastId_guid` ON `episodes` (`podcastId`, `guid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_episodes_pubDate` ON `episodes` (`pubDate`)")
            }
        }

        /** v13: per-podcast shortest ad. */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "podcast_settings", "minAdSec", "INTEGER")
            }
        }

        /** v14: ads marked by hand, waiting to be added to the ad catalog. */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "episode_segments", "catalogPending", "INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Columns from main's v6 and v7, for test databases of the ad-skip branch that skipped them. */
        private fun ensureMainColumns(db: SupportSQLiteDatabase) {
            addColumnIfMissing(db, "episodes", "episodeNumber", "INTEGER")
            addColumnIfMissing(db, "episodes", "seasonNumber", "INTEGER")
            addColumnIfMissing(db, "podcast_settings", "autoArchiveRegex", "TEXT")
        }

        /** Ad-skip columns and tables; safe to run again. */
        private fun createAdSkip(db: SupportSQLiteDatabase) {
            addColumnIfMissing(db, "podcast_settings", "adSkipMode", "TEXT NOT NULL DEFAULT 'DEFAULT'")
            addColumnIfMissing(db, "episodes", "chaptersUrl", "TEXT")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `episode_segments` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `episodeId` INTEGER NOT NULL, " +
                    "`startMs` INTEGER NOT NULL, `endMs` INTEGER NOT NULL, `source` TEXT NOT NULL, " +
                    "`label` TEXT, `rejected` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`episodeId`) REFERENCES `episodes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_episode_segments_episodeId` ON `episode_segments` (`episodeId`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `episode_fingerprints` (" +
                    "`episodeId` INTEGER NOT NULL, `podcastId` INTEGER NOT NULL, `version` INTEGER NOT NULL, " +
                    "`hashes` BLOB NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`episodeId`), " +
                    "FOREIGN KEY(`episodeId`) REFERENCES `episodes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_episode_fingerprints_podcastId` ON `episode_fingerprints` (`podcastId`)",
            )
        }

        private fun addColumnIfMissing(db: SupportSQLiteDatabase, table: String, column: String, definition: String) {
            val exists = db.query("PRAGMA table_info(`$table`)").use { cursor ->
                val name = cursor.getColumnIndex("name")
                var found = false
                while (!found && cursor.moveToNext()) found = cursor.getString(name) == column
                found
            }
            if (!exists) db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $definition")
        }

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "podcasts.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14)
                // Wraps SQLite so Sentry performance traces include DB spans.
                // It is a no-op when Sentry isn't initialised.
                .openHelperFactory(
                    object : SupportSQLiteOpenHelper.Factory {
                        override fun create(
                            configuration: SupportSQLiteOpenHelper.Configuration,
                        ): SupportSQLiteOpenHelper = SentrySupportSQLiteOpenHelper.create(
                            FrameworkSQLiteOpenHelperFactory().create(configuration),
                        )
                    },
                )
                .build()
    }
}
