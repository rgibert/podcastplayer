package ca.gibert.podcastplayer.adskip

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChapterJsonTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Test
    fun `parses chapters with optional end times`() {
        val text = """
            {"version": "1.2.0", "chapters": [
              {"startTime": 0, "title": "Intro"},
              {"startTime": 62.5, "endTime": 120, "title": "Ad break", "toc": false},
              {"title": "no start"},
              {"startTime": 120.25, "title": "Topic", "img": "https://example.com/a.jpg"}
            ]}
        """.trimIndent()
        assertEquals(
            listOf(
                Chapter(0, null, "Intro"),
                Chapter(62_500, 120_000, "Ad break"),
                Chapter(120_250, null, "Topic"),
            ),
            ChapterJson.parse(json, text),
        )
    }

    @Test
    fun `odd documents give no chapters`() {
        assertEquals(emptyList(), ChapterJson.parse(json, "[]"))
        assertEquals(emptyList(), ChapterJson.parse(json, """{"chapters": "none"}"""))
    }

    /** Feeds choose this file, and only a SerializationException is handled as "not a chapters file". */
    @Test
    fun `extremely nested documents are rejected without overflowing the stack`() {
        val text = """{"chapters": """ + "[".repeat(200_000) + "]".repeat(200_000) + "}"
        assertFailsWith<SerializationException> { ChapterJson.parse(json, text) }
    }
}
