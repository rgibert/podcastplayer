package ca.gibert.podcastplayer.data.repo

import java.util.regex.PatternSyntaxException

/**
 * Per-podcast "mark episodes played as they arrive when their title matches" rule. The pattern is a regular
 * expression matched case-insensitively anywhere in the title (so a plain word works too);
 * anchors like `^` and `$` and inline flags like `(?-i)` are available for finer control.
 */
object AutoMarkPlayed {
    /** The compiled rule, or null when [pattern] is blank or not a valid regex (rule off). */
    fun compile(pattern: String?): Regex? {
        if (pattern.isNullOrBlank()) return null
        return try {
            Regex(pattern, RegexOption.IGNORE_CASE)
        } catch (_: PatternSyntaxException) {
            null
        }
    }

    /** A short description of why [pattern] isn't a valid regex, or null if it's fine (or blank). */
    fun error(pattern: String): String? {
        if (pattern.isBlank()) return null
        return try {
            Regex(pattern)
            null
        } catch (e: PatternSyntaxException) {
            e.description ?: "Invalid pattern"
        }
    }

    fun matches(rule: Regex?, title: String): Boolean = rule != null && rule.containsMatchIn(title)
}
