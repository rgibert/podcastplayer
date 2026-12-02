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
    ],
    version = 2,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun podcastDao(): PodcastDao
    abstract fun episodeDao(): EpisodeDao
    abstract fun downloadDao(): DownloadDao
    abstract fun queueDao(): QueueDao

    companion object {
        /** v2: per-podcast "show archived episodes" toggle. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE podcast_settings ADD COLUMN showArchived INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "podcasts.db")
                .addMigrations(MIGRATION_1_2)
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
