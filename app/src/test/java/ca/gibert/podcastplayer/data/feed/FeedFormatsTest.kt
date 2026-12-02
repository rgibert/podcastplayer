package ca.gibert.podcastplayer.data.feed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FeedFormatsTest {
    @Test
    fun durations() {
        assertEquals(3600L, Durations.parse("3600"))
        assertEquals(3570L, Durations.parse("59:30"))
        assertEquals(3723L, Durations.parse("1:02:03"))
        assertEquals(3723L, Durations.parse("01:02:03.500"))
        assertNull(Durations.parse(""))
        assertNull(Durations.parse("abc"))
        assertNull(Durations.parse("0"))
        assertNull(Durations.parse("1:2:3:4"))
    }

    @Test
    fun durationFormatting() {
        assertEquals("1:02:03", Durations.format(3723))
        assertEquals("4:05", Durations.format(245))
        assertEquals("1h 2m", Durations.formatShort(3723))
        assertEquals("45m", Durations.formatShort(2700))
        assertEquals("2h", Durations.formatShort(7200))
        assertEquals("30s", Durations.formatShort(30))
    }

    @Test
    fun rfc822Dates() {
        val expected = 1796119200000L // 2026-12-01T10:00:00Z
        assertEquals(expected, FeedDates.parse("Tue, 01 Dec 2026 10:00:00 +0000"))
        assertEquals(expected, FeedDates.parse("Tue, 1 Dec 2026 10:00:00 GMT"))
        assertEquals(expected, FeedDates.parse("Tue, 01 Dec 2026 05:00:00 EST"))
        assertEquals(expected, FeedDates.parse("Tue, 01 Dec 2026 11:00:00 +01:00"))
        assertEquals(expected, FeedDates.parse("01 Dec 2026 10:00 +0000"))
        // Wrong weekday is tolerated.
        assertEquals(expected, FeedDates.parse("Fri, 01 Dec 2026 10:00:00 +0000"))
        // Missing zone assumes UTC.
        assertEquals(expected, FeedDates.parse("Tue, 01 Dec 2026 10:00:00"))
    }

    @Test
    fun isoDates() {
        assertEquals(1796119200000L, FeedDates.parse("2026-12-01T10:00:00Z"))
        assertEquals(1796083200000L, FeedDates.parse("2026-12-01"))
    }

    @Test
    fun garbageIsNull() {
        assertNull(FeedDates.parse("sometime last week"))
        assertNull(FeedDates.parse(null))
    }
}
