package ca.gibert.podcastplayer.data.feed

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoField
import java.util.Locale

object Durations {
    /** Parses itunes:duration: "3600", "59:30", "1:02:03", "1:02:03.500". */
    fun parse(raw: String?): Long? {
        val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parts = s.split(':')
        if (parts.size > 3) return null
        var total = 0.0
        for (part in parts) {
            val v = part.trim().toDoubleOrNull() ?: return null
            if (v < 0) return null
            total = total * 60 + v
        }
        return total.toLong().takeIf { it > 0 }
    }

    /** Formats seconds as h:mm:ss or m:ss. */
    fun format(totalSec: Long): String {
        val s = totalSec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    /** Short human form used in lists: "1h 5m", "42m", "30s". */
    fun formatShort(totalSec: Long): String {
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            m > 0 -> "${m}m"
            else -> "${totalSec}s"
        }
    }
}

object FeedDates {
    private val zoneAbbreviations = mapOf(
        "UT" to "+0000", "GMT" to "+0000", "Z" to "+0000",
        "EST" to "-0500", "EDT" to "-0400", "CST" to "-0600", "CDT" to "-0500",
        "MST" to "-0700", "MDT" to "-0600", "PST" to "-0800", "PDT" to "-0700",
        "BST" to "+0100", "CET" to "+0100", "CEST" to "+0200", "AEST" to "+1000",
    )

    // RFC 822 without the weekday (stripped first, since feeds often get it wrong),
    // optional seconds, numeric offset.
    private val rfc822: DateTimeFormatter = DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .parseLenient()
        .appendPattern("d MMM ")
        .appendValueReduced(ChronoField.YEAR, 2, 4, 1970)
        .appendPattern(" H:mm")
        .optionalStart().appendPattern(":ss").optionalEnd()
        .appendPattern(" xx")
        .toFormatter(Locale.ENGLISH)

    /** Parses common feed date formats to epoch millis, or null. */
    fun parse(raw: String?): Long? {
        var s = raw?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() } ?: return null
        // Normalise named zones and "+00:00" style offsets for the RFC 822 parser.
        val lastSpace = s.lastIndexOf(' ')
        if (lastSpace > 0) {
            val zone = s.substring(lastSpace + 1)
            val replacement = zoneAbbreviations[zone.uppercase(Locale.ROOT)]
                ?: if (Regex("[+-]\\d{2}:\\d{2}").matches(zone)) zone.replace(":", "") else null
            if (replacement != null) s = s.substring(0, lastSpace + 1) + replacement
        }
        s = s.replace(Regex("^[A-Za-z]+,\\s*"), "")
        try {
            return ZonedDateTime.parse(s, rfc822).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
        }
        try {
            return ZonedDateTime.parse(raw!!.trim(), DateTimeFormatter.ISO_DATE_TIME).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
        }
        try {
            return LocalDateTime.parse(raw!!.trim(), DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                .toInstant(ZoneOffset.UTC).toEpochMilli()
        } catch (_: DateTimeParseException) {
        }
        try {
            return LocalDate.parse(raw!!.trim()).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        } catch (_: DateTimeParseException) {
        }
        // Fallback: tolerate a missing zone by assuming UTC.
        try {
            return ZonedDateTime.parse("$s +0000", rfc822).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
        }
        return null
    }
}

object EpisodeNumbers {
    /** "S2 E14", "E14", or null when the feed gives no episode number. */
    fun label(episode: Int?, season: Int?): String? = when {
        episode == null -> null
        season == null -> "E$episode"
        else -> "S$season E$episode"
    }
}
