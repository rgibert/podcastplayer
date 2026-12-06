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

    @Test
    fun plainCommentTextIsEscapedAndLinked() {
        assertEquals(
            """a &lt;b&gt; &amp; <a href="seek:83">1:23</a><br>see <a href="https://x.example/a?b=1&amp;c=2">""" +
                """https://x.example/a?b=1&amp;c=2</a>.""",
            ShowNotesFormatter.plainToHtml("a <b> & 1:23\nsee https://x.example/a?b=1&c=2."),
        )
    }

    @Test
    fun timestampsInsideCommentLinksAreLeftAlone() {
        assertEquals(
            """<a href="https://youtu.be/x?t=1:23">https://youtu.be/x?t=1:23</a> <a href="seek:5">0:05</a>""",
            ShowNotesFormatter.plainToHtml("https://youtu.be/x?t=1:23 0:05"),
        )
    }
}
