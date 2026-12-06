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
    ],
    version = 7,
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

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "podcasts.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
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
