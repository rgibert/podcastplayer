package ca.gibert.podcastplayer.ui

import ca.gibert.podcastplayer.ui.episode.ShowNotesFormatter
import kotlin.test.Test
import kotlin.test.assertEquals

class ShowNotesFormatterTest {
    @Test
    fun linksTimestampsInText() {
        assertEquals(
            """<p>Intro <a href="seek:0">0:00</a>, topic at <a href="seek:3723">1:02:03</a></p>""",
            ShowNotesFormatter.linkTimestamps("<p>Intro 0:00, topic at 1:02:03</p>"),
        )
    }

    @Test
    fun leavesTagsAndExistingLinksAlone() {
        val html = """<a href="https://x.example/t=12:30">see 12:30</a> <img alt="10:00">"""
        assertEquals(html, ShowNotesFormatter.linkTimestamps(html))
    }

    @Test
    fun ignoresNonTimes() {
        assertEquals("ratio 3:2:1:0 and 12:345", ShowNotesFormatter.linkTimestamps("ratio 3:2:1:0 and 12:345"))
    }
}
