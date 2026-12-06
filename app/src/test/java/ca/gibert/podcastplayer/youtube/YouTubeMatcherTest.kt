package ca.gibert.podcastplayer.youtube

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class YouTubeMatcherTest {
    private val day = 24L * 60 * 60 * 1000
    private val t0 = 1_780_000_000_000L

    private fun ep(id: Long, title: String, daysAgo: Int) = EpisodeToMatch(id, title, t0 - daysAgo * day)
    private fun video(id: String, title: String, daysAgo: Double) = YouTubeVideo(id, title, t0 - (daysAgo * day).toLong())

    @Test
    fun matchesTitlesWithShowNameAndGuestsAdded() {
        val matches = YouTubeMatcher.match(
            listOf(ep(1, "#212: The Future of Batteries", 0), ep(2, "#211: Why Bridges Fall Down", 7)),
            listOf(
                video("v212_______", "The Future of Batteries (with Dr. Ada) | The Science Show #212", 0.5),
                video("v211_______", "Why Bridges Fall Down | The Science Show Ep. 211", 7.0),
            ),
        )
        assertEquals(mapOf(1L to "v212_______", 2L to "v211_______"), matches)
    }

    @Test
    fun ignoresCaseAccentsPunctuationAndLeadingZeros() {
        val matches = YouTubeMatcher.match(
            listOf(ep(1, "Episode 007 — Café Society!", 0)),
            listOf(video("vid________", "EPISODE 7: cafe society", 1.0)),
        )
        assertEquals(mapOf(1L to "vid________"), matches)
    }

    @Test
    fun differentNumbersNeverMatch() {
        val matches = YouTubeMatcher.match(
            listOf(ep(1, "Weekly News Roundup 124", 0)),
            listOf(video("v123_______", "Weekly News Roundup 123", 0.0)),
        )
        assertTrue(matches.isEmpty())
    }

    @Test
    fun sameTitlesGoToTheClosestDates() {
        val matches = YouTubeMatcher.match(
            listOf(ep(1, "Listener Questions Mailbag", 0), ep(2, "Listener Questions Mailbag", 7)),
            listOf(
                video("vNew_______", "Listener Questions Mailbag", 0.2),
                video("vOld_______", "Listener Questions Mailbag", 7.1),
            ),
        )
        assertEquals(mapOf(1L to "vNew_______", 2L to "vOld_______"), matches)
    }

    @Test
    fun farApartDatesAndUnrelatedTitlesDontMatch() {
        val matches = YouTubeMatcher.match(
            listOf(ep(1, "Interview with a Beekeeper", 0), ep(2, "The Moon Landing Revisited", 0)),
            listOf(
                video("vBees______", "Interview with a Beekeeper", 30.0),
                video("vCooking___", "Ten Minute Pasta Recipes", 0.0),
            ),
        )
        assertTrue(matches.isEmpty())
    }

    @Test
    fun shortTitlesNeedToMatchWhole() {
        val matches = YouTubeMatcher.match(
            listOf(ep(1, "Q&A", 0)),
            listOf(video("vLong______", "Q&A about gardening and a lot more besides", 0.0)),
        )
        assertTrue(matches.isEmpty())
    }

    @Test
    fun skipsTakenVideosAndUsesEachVideoOnce() {
        val matches = YouTubeMatcher.match(
            listOf(ep(1, "Deep Sea Creatures Explained", 0), ep(2, "Deep Sea Creatures Explained", 1)),
            listOf(video("vTaken_____", "Deep Sea Creatures Explained", 0.0), video("vFree______", "Deep Sea Creatures Explained", 1.0)),
            taken = setOf("vTaken_____"),
        )
        assertEquals(1, matches.size)
        assertEquals("vFree______", matches.values.single())
    }
}
