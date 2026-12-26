package ca.gibert.podcastplayer.data.db

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import org.json.JSONArray
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
class MigrationTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    /** Creates the database file as [version] of the app did, from its exported schema. */
    private fun createAt(version: Int, name: String, fill: (SQLiteDatabase) -> Unit) {
        val schema = JSONObject(File("schemas/${AppDatabase::class.java.name}/$version.json").readText()).getJSONObject("database")
        val file = context.getDatabasePath(name).also { it.parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            for (entity in schema.getJSONArray("entities").objects()) {
                val table = entity.getString("tableName")
                val statements = listOf(entity) + (entity.optJSONArray("indices")?.objects() ?: emptyList())
                for (s in statements) db.execSQL(s.getString("createSql").replace("\${TABLE_NAME}", table))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            fill(db)
            db.version = version
        }
    }

    @Test
    fun `13 to 14 keeps segments, none of them waiting to be learned`() {
        createAt(13, "migration.db") { db ->
            db.execSQL("INSERT INTO podcasts (id, feedUrl, title, subscribedAt) VALUES (1, 'feed', 'Podcast', 0)")
            db.execSQL(
                "INSERT INTO episodes (id, podcastId, guid, title, pubDate, enclosureUrl, playedState, positionMs) " +
                    "VALUES (1, 1, 'guid', 'Episode', 0, 'url', 'UNPLAYED', 0)",
            )
            db.execSQL("INSERT INTO episode_segments (episodeId, startMs, endMs, source, rejected) VALUES (1, 5, 10, 'REPEAT', 1)")
        }
        // Opening it runs the migration, and Room checks the result against the current schema.
        val db = Room.databaseBuilder(context, AppDatabase::class.java, "migration.db")
            .addMigrations(AppDatabase.MIGRATION_13_14)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase
            .query("SELECT startMs, endMs, rejected, catalogPending FROM episode_segments").use { c ->
                assertEquals(1, c.count)
                c.moveToFirst()
                assertEquals(listOf(5, 10, 1, 0), (0..3).map { c.getInt(it) })
            }
        db.close()
    }
}
