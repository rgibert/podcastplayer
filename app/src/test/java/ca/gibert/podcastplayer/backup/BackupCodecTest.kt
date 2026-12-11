package ca.gibert.podcastplayer.backup

import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.AutoAddMode
import ca.gibert.podcastplayer.data.db.EpisodeEntity
import ca.gibert.podcastplayer.data.db.LibraryOrderEntity
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.db.PodcastSettingsEntity
import ca.gibert.podcastplayer.data.settings.LibrarySort
import ca.gibert.podcastplayer.data.settings.PlaybackEffects
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackupCodecTest {

    private val sample = BackupFile(
        createdAt = "2026-12-05T19:00:00Z",
        subscriptions = listOf(
            BackupPodcast("https://a/feed", "A", 1, BackupPodcastSettings(speed = 1.5f, autoAddToQueue = AutoAddMode.TOP, autoMarkPlayedRegex = "trailer")),
        ),
        folders = listOf(BackupFolder("News", 2, listOf("https://a/feed"))),
        episodes = listOf(
            BackupEpisode("https://a/feed", "g1", "https://a/1.mp3", PlayedState.IN_PROGRESS, 61_000, lastPlayedAt = 10),
            BackupEpisode("https://a/feed", "g2", "https://a/2.mp3", PlayedState.PLAYED, playedAt = 20),
        ),
        library = BackupLibrary(
            sort = LibrarySort.MANUAL,
            podcastOrder = mapOf("https://a/feed" to 0, "https://b/feed" to 1),
            folderOrder = mapOf("News" to 0),
        ),
        playback = BackupPlaybackEffects(speed = 1.8f, trimSilence = true),
    )

    @Test
    fun roundTrips() {
        assertEquals(sample, BackupCodec.decode(BackupCodec.encode(sample)))
    }

    @Test
    fun toleratesUnknownFieldsAndValues() {
        val text = """{"formatVersion":1,"future":true,"subscriptions":[{"feedUrl":"https://a/feed",
            "settings":{"autoAddToQueue":"SIDEWAYS"}}],"episodes":[{"feedUrl":"https://a/feed","guid":"g","playedState":"HALF"}]}"""
        val file = BackupCodec.decode(text)
        assertEquals(AutoAddMode.OFF, file.subscriptions.single().settings!!.autoAddToQueue)
        assertEquals(PlayedState.UNPLAYED, file.episodes.single().playedState)
    }

    @Test
    fun readsArchivedFromOlderFilesButNeverWritesIt() {
        val text = """{"formatVersion":1,"episodes":[{"feedUrl":"https://a/feed","guid":"g","archived":true}]}"""
        val file = BackupCodec.decode(text)
        assertTrue(file.episodes.single().archived)
        assertFalse("archived" in BackupCodec.encode(sample))
    }

    @Test
    fun ignoresUpNextFromOlderFiles() {
        val text = """{"formatVersion":1,"subscriptions":[{"feedUrl":"https://a/feed"}],
            "upNext":[{"feedUrl":"https://a/feed","guid":"g1","enclosureUrl":"https://a/1.mp3"}]}"""
        val file = BackupCodec.decode(text)
        assertEquals("https://a/feed", file.subscriptions.single().feedUrl)
        assertFalse("upNext" in BackupCodec.encode(file))
    }

    @Test
    fun rejectsNewerFormats() {
        assertFailsWith<IllegalArgumentException> { BackupCodec.decode("""{"formatVersion":99}""") }
    }

    @Test
    fun backupReplacesUntouchedOrOlderLocalState() {
        val backup = BackupEpisode("https://a/feed", "g1", playedState = PlayedState.PLAYED, playedAt = 500)
        assertTrue(BackupCodec.backupWins(episode(), backup))
        assertTrue(BackupCodec.backupWins(episode(PlayedState.IN_PROGRESS, 1_000, lastPlayedAt = 100), backup))
        assertFalse(BackupCodec.backupWins(episode(PlayedState.IN_PROGRESS, 1_000, lastPlayedAt = 900), backup))
    }

    private fun episode(state: PlayedState = PlayedState.UNPLAYED, positionMs: Long = 0, lastPlayedAt: Long? = null) =
        EpisodeEntity(
            id = 1, podcastId = 1, guid = "g1", title = "t", description = null, pubDate = 0, durationSec = null,
            enclosureUrl = "https://a/1.mp3", enclosureType = null, enclosureLength = null, imageUrl = null,
            playedState = state, positionMs = positionMs, lastPlayedAt = lastPlayedAt,
        )

    @Test
    fun filesWithoutLibraryStillDecode() {
        val file = BackupCodec.decode("""{"formatVersion":1,"subscriptions":[]}""")
        assertEquals(null, file.library)
    }

    @Test
    fun unknownSortDecodesAsNull() {
        val file = BackupCodec.decode("""{"formatVersion":1,"library":{"sort":"RANDOM"}}""")
        assertEquals(null, file.library!!.sort)
    }

    @Test
    fun restoredOrderMapsFeedsAndFolderNamesToTileKeysAndSkipsUnknown() {
        val lib = BackupLibrary(
            sort = LibrarySort.MANUAL,
            podcastOrder = mapOf("https://a/feed" to 2, "https://gone/feed" to 0),
            folderOrder = mapOf("News" to 1, "Missing" to 3),
        )
        val rows = BackupCodec.restoredOrder(lib, mapOf("https://a/feed" to 7L), mapOf("news" to 4L))
        assertEquals(
            setOf(LibraryOrderEntity("p7", 2), LibraryOrderEntity("f4", 1)),
            rows.toSet(),
        )
    }

    @Test
    fun filesWithoutPlaybackStillDecodeAndKeepLocalEffects() {
        val file = BackupCodec.decode("""{"formatVersion":1}""")
        assertEquals(null, file.playback)
        assertEquals(null, BackupCodec.restoredEffects(PlaybackEffects(), file.playback))
    }

    @Test
    fun globalSpeedIsRestoredOntoDefaultsOnly() {
        val backup = BackupPlaybackEffects(speed = 1.8f, trimSilence = true)
        assertEquals(PlaybackEffects(1.8f, trimSilence = true), BackupCodec.restoredEffects(PlaybackEffects(), backup))
        assertEquals(null, BackupCodec.restoredEffects(PlaybackEffects(speed = 1.2f), backup))
    }

    @Test
    fun showSettingsAreRestoredOntoExistingShowsWithDefaultSettingsOnly() {
        val backup = BackupPodcastSettings(effectsOverride = true, speed = 1.5f)
        val restored = BackupCodec.restoredSettings(PodcastSettingsEntity(podcastId = 3), backup, 3)
        assertEquals(1.5f, restored!!.speed)
        assertEquals(3L, restored.podcastId)
        assertTrue(restored.effectsOverride)
        assertEquals(1.5f, BackupCodec.restoredSettings(null, backup, 3)!!.speed)
        assertEquals(null, BackupCodec.restoredSettings(PodcastSettingsEntity(podcastId = 3, speed = 2f), backup, 3))
        assertEquals(null, BackupCodec.restoredSettings(PodcastSettingsEntity(podcastId = 3), null, 3))
    }

    @Test
    fun showEffectsAreOnlyBackedUpWhenOverridden() {
        val off = BackupPodcastSettings.from(PodcastSettingsEntity(podcastId = 3, speed = 1.7f, trimSilence = true))
        assertEquals(null, off.speed)
        assertEquals(null, off.trimSilence)
        assertEquals(null, off.volumeBoost)
        assertFalse(BackupCodec.encode(BackupFile(subscriptions = listOf(BackupPodcast("u", settings = off)))).contains("\"speed\""))
        assertEquals(PodcastSettingsEntity(podcastId = 3), off.toEntity(3))

        val on = BackupPodcastSettings.from(PodcastSettingsEntity(podcastId = 3, effectsOverride = true, speed = 1.7f))
        assertEquals(1.7f, on.speed)
        assertEquals(1.7f, on.toEntity(3).speed)
    }

    @Test
    fun olderFilesWithEffectsButNoOverrideRestoreDefaults() {
        val file = BackupCodec.decode(
            """{"formatVersion":1,"subscriptions":[{"feedUrl":"u","settings":{"effectsOverride":false,"speed":2.0,"trimSilence":true}}]}""",
        )
        assertEquals(PodcastSettingsEntity(podcastId = 1), file.subscriptions[0].settings!!.toEntity(1))
    }

    @Test
    fun autoMarkPlayedRegexRoundTripsAndIsOmittedWhenOff() {
        val on = BackupPodcastSettings.from(PodcastSettingsEntity(podcastId = 3, autoMarkPlayedRegex = "^bonus"))
        assertEquals("^bonus", on.toEntity(3).autoMarkPlayedRegex)
        // Still written under the name older backups used.
        assertTrue(BackupCodec.encode(BackupFile(subscriptions = listOf(BackupPodcast("u", settings = on)))).contains("\"autoArchiveRegex\""))

        val off = BackupPodcastSettings.from(PodcastSettingsEntity(podcastId = 3, autoMarkPlayedRegex = " "))
        assertFalse(BackupCodec.encode(BackupFile(subscriptions = listOf(BackupPodcast("u", settings = off)))).contains("autoArchiveRegex"))
        assertEquals(PodcastSettingsEntity(podcastId = 3), off.toEntity(3))
    }

    @Test
    fun `shortest ad round-trips and an unknown value restores the default`() {
        val on = BackupPodcastSettings.from(PodcastSettingsEntity(podcastId = 3, minAdSec = 10))
        assertEquals(10, on.toEntity(3).minAdSec)
        val off = BackupPodcastSettings.from(PodcastSettingsEntity(podcastId = 3))
        assertFalse(BackupCodec.encode(BackupFile(subscriptions = listOf(BackupPodcast("u", settings = off)))).contains("minAdSec"))
        assertEquals(null, BackupPodcastSettings(minAdSec = 3).toEntity(3).minAdSec)
    }

    @Test
    fun `global skip ads setting round-trips and is optional`() {
        val file = BackupFile(adSkipMode = AdSkipMode.AUTO)
        assertEquals(AdSkipMode.AUTO, BackupCodec.decode(BackupCodec.encode(file)).adSkipMode)
        assertEquals(null, BackupCodec.decode("""{"formatVersion":1}""").adSkipMode)
        assertEquals(null, BackupCodec.decode("""{"formatVersion":1,"adSkipMode":"SOMETIMES"}""").adSkipMode)
    }

    @Test
    fun `ad catalog entries round-trip as Base64 fingerprints`() {
        val entity = ca.gibert.podcastplayer.data.db.AdCatalogEntity(
            version = 1,
            hashes = byteArrayOf(1, 2, 3, 4, -1, -2, -3, -4),
            lengthMs = 30_000,
            rejected = true,
            sourcePodcastId = 9,
            firstSeenAt = 100,
            lastSeenAt = 200,
            matchCount = 3,
        )
        val file = BackupCodec.decode(BackupCodec.encode(BackupFile(adCatalog = listOf(BackupAd.from(entity)))))
        val back = file.adCatalog.single().toEntity()
        assertTrue(back.hashes.contentEquals(entity.hashes))
        assertEquals(listOf(1, 30_000L, true, 100L, 200L, 3), listOf(back.version, back.lengthMs, back.rejected, back.firstSeenAt, back.lastSeenAt, back.matchCount))
        assertEquals(null, back.sourcePodcastId)
        assertEquals(emptyList(), BackupCodec.decode("""{"formatVersion":1}""").adCatalog)
        assertFailsWith<IllegalArgumentException> { BackupAd(version = 1, hashes = "not base64!").toEntity() }
    }
}
