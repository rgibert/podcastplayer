package ca.gibert.podcastplayer.adskip

import android.app.Application
import androidx.room.Room
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.EpisodeFingerprintEntity
import ca.gibert.podcastplayer.data.db.EpisodeSegmentEntity
import ca.gibert.podcastplayer.data.db.SegmentSource
import ca.gibert.podcastplayer.data.settings.SettingsStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What marking an ad by hand does to the catalog and to other downloads, in a real database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
class MarkedAdDatabaseTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val dao = db.adSkipDao()
    private val repository = repository(learnDelayMs = 500)
    private val random = Random(3)
    private val duration = 660_000L

    private fun repository(learnDelayMs: Long) =
        AdSkipRepository(context, db, OkHttpClient(), Json, SettingsStore(context), learnDelayMs = learnDelayMs)

    private fun audio(seconds: Int) = IntArray(framesFor(seconds)) { random.nextInt() or 1 }

    private fun framesFor(seconds: Int) = seconds * 1000 / Fingerprinter.HOP_MS

    /** The same 60 s ad at 300 s in episode 1, between two pauses, and at 100 s in episode 2. */
    @Before
    fun setUp() = runBlocking<Unit> {
        val ad = audio(60)
        val first = audio(300) + ad + audio(300)
        for (at in listOf(300, 360)) first.fill(0, framesFor(at), framesFor(at) + 3)
        sql("INSERT INTO podcasts (id, feedUrl, title, subscribedAt) VALUES (1, 'feed', 'Podcast', 0)")
        addEpisode(1, first)
        addEpisode(2, audio(100) + ad + audio(300))
    }

    @After
    fun tearDown() = db.close()

    private fun sql(statement: String) = db.openHelper.writableDatabase.execSQL(statement)

    private suspend fun addEpisode(id: Long, hashes: IntArray) {
        sql(
            "INSERT INTO episodes (id, podcastId, guid, title, pubDate, enclosureUrl, playedState, positionMs) " +
                "VALUES ($id, 1, 'guid$id', 'Episode $id', 0, 'url', 'UNPLAYED', 0)",
        )
        sql(
            "INSERT INTO downloads (episodeId, status, localPath, bytesDownloaded, attempts, queuedAt) " +
                "VALUES ($id, 'DONE', '/none$id', 0, 0, 0)",
        )
        dao.upsertFingerprint(EpisodeFingerprintEntity(id, 1, Fingerprinter.VERSION, Fingerprinter.toBytes(hashes), 0))
    }

    private fun assertNear(expected: Long, actual: Long) =
        assertTrue(abs(expected - actual) <= 2_500, "expected about $expected, was $actual")

    /** Learning and forgetting run in the background: retries [check] until it passes. */
    private suspend fun eventually(check: suspend () -> Unit) {
        repeat(100) {
            try {
                return check()
            } catch (e: AssertionError) {
                delay(100)
            } catch (e: NoSuchElementException) {
                delay(100) // single() on a row that isn't there yet
            }
        }
        check()
    }

    private suspend fun assertLearned(seconds: Int) = eventually {
        assertNear(seconds * 1000L, dao.catalog(Fingerprinter.VERSION).single().lengthMs)
        val found = dao.segments(2).single()
        assertNear(100_000, found.startMs)
        assertNear(100_000 + seconds * 1000L, found.endMs)
        assertEquals(false, dao.segments(1).single().catalogPending)
    }

    private suspend fun assertForgotten() = eventually {
        assertEquals(0, dao.catalog(Fingerprinter.VERSION).size)
        assertEquals(0, dao.segments(2).size)
    }

    @Test
    fun `a marked ad is learned and found in another download, once the wait is over`() = runBlocking<Unit> {
        val marked = repository.markAd(1, 330_000, duration)!!.segment
        assertNear(300_000, marked.startMs)
        assertNear(360_000, marked.endMs)
        assertEquals(0, dao.catalog(Fingerprinter.VERSION).size)
        assertNull(repository.markAd(1, 340_000, duration), "already in a known ad")
        assertLearned(60)
    }

    @Test
    fun `an undone mark is never learned`() = runBlocking<Unit> {
        repository.undoMark(repository.markAd(1, 330_000, duration)!!)
        delay(1_500)
        assertEquals(0, dao.segments(1).size)
        assertForgotten()
    }

    @Test
    fun `shortening a learned mark takes the rest out of the catalog and other downloads`() = runBlocking<Unit> {
        val marked = repository.markAd(1, 330_000, duration)!!.segment
        assertLearned(60)
        repository.adjustMark(marked.id, marked.startMs, marked.endMs - 20_000)
        assertLearned(40)
    }

    @Test
    fun `removing a learned mark forgets it everywhere, without a not-an-ad entry`() = runBlocking<Unit> {
        val marked = repository.markAd(1, 330_000, duration)!!.segment
        assertLearned(60)
        repository.reject(marked.id)
        assertEquals(0, dao.segments(1).size)
        assertForgotten()
    }

    @Test
    fun `a tap right after a marked ad makes it longer, and undo makes it as it was`() = runBlocking<Unit> {
        val id = dao.insertSegment(EpisodeSegmentEntity(episodeId = 1, startMs = 300_000, endMs = 330_000, source = SegmentSource.MANUAL))
        val longer = repository.markAd(1, 335_000, duration)!!
        assertEquals(id, longer.segment.id)
        assertEquals(300_000L, dao.segments(1).single().startMs)
        assertNear(360_000, dao.segments(1).single().endMs)
        repository.undoMark(longer)
        assertEquals(330_000L, dao.segments(1).single().endMs)
    }

    @Test
    fun `a mark left waiting when the app closed is learned by the catch-up`() = runBlocking<Unit> {
        repository(learnDelayMs = 3_600_000).markAd(1, 330_000, duration)
        assertEquals(true, dao.segments(1).single().catalogPending)
        repository(learnDelayMs = 3_600_000).learnPendingMarks()
        assertLearned(60)
    }

    @Test
    fun `a mark made while streaming is not learned`() = runBlocking<Unit> {
        sql("DELETE FROM downloads WHERE episodeId = 1")
        repository.markAd(1, 330_000, duration)
        assertEquals(false, dao.segments(1).single().catalogPending)
        delay(1_500)
        assertEquals(0, dao.catalog(Fingerprinter.VERSION).size)
    }
}
