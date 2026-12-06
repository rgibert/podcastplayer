package ca.gibert.podcastplayer.youtube

import java.net.URI
import java.net.URLDecoder

/** A YouTube channel as the user typed it: an id, a handle, or a legacy username. */
sealed interface ChannelRef {
    /** A `UC…` channel id; usable without the API. */
    data class Id(val id: String) : ChannelRef

    /** An `@handle` (without the `@`), or a `/c/` custom name, which usually matches the handle. */
    data class Handle(val handle: String) : ChannelRef

    /** A legacy `/user/` name. */
    data class Username(val name: String) : ChannelRef
}

/** Reads YouTube video and channel ids out of the links people paste and feeds carry. */
object YouTubeIds {
    private val videoIdPattern = Regex("^[A-Za-z0-9_-]{11}$")
    private val channelIdPattern = Regex("^UC[A-Za-z0-9_-]{22}$")
    private val handlePattern = Regex("^[A-Za-z0-9._-]{3,30}$")
    private val usernamePattern = Regex("^[A-Za-z0-9._-]{1,100}$")

    private val youtubeHosts = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtube-nocookie.com",
        "www.youtube-nocookie.com",
    )

    fun isVideoId(s: String): Boolean = videoIdPattern.matches(s)

    fun isChannelId(s: String): Boolean = channelIdPattern.matches(s)

    /**
     * The video id in a YouTube watch, short, live, embed or youtu.be link, or a bare 11-character id.
     * Null for anything else, including channel and playlist links.
     */
    fun videoId(input: String?): String? {
        val raw = input?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (isVideoId(raw)) return raw
        val uri = parse(raw) ?: return null
        val host = uri.host?.lowercase() ?: return null
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        val id = when {
            host == "youtu.be" || host == "www.youtu.be" -> segments.firstOrNull()
            host in youtubeHosts -> when (segments.firstOrNull()) {
                "watch" -> query(uri, "v")
                "shorts", "live", "embed", "v", "e" -> segments.getOrNull(1)
                else -> null
            }
            else -> null
        }
        return id?.takeIf(::isVideoId)
    }

    /** A YouTube link for [videoId], starting at [startSec] when given. */
    fun watchUrl(videoId: String, startSec: Long? = null): String =
        "https://www.youtube.com/watch?v=$videoId" + (startSec?.takeIf { it > 0 }?.let { "&t=${it}s" } ?: "")

    /**
     * The channel in a channel link (`/channel/UC…`, `/@handle`, `/c/name`, `/user/name`), an `@handle`,
     * or a bare `UC…` id. Null for anything else.
     */
    fun channel(input: String?): ChannelRef? {
        val raw = input?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (isChannelId(raw)) return ChannelRef.Id(raw)
        if (raw.startsWith("@")) return raw.drop(1).takeIf { handlePattern.matches(it) }?.let(ChannelRef::Handle)
        val uri = parse(raw) ?: return null
        if (uri.host?.lowercase() !in youtubeHosts) return null
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }.map(::decode)
        val first = segments.firstOrNull() ?: return null
        val second = segments.getOrNull(1)
        return when {
            first.startsWith("@") -> first.drop(1).takeIf { handlePattern.matches(it) }?.let(ChannelRef::Handle)
            first == "channel" -> second?.takeIf(::isChannelId)?.let(ChannelRef::Id)
            first == "c" -> second?.takeIf { handlePattern.matches(it) }?.let(ChannelRef::Handle)
            first == "user" -> second?.takeIf { usernamePattern.matches(it) }?.let(ChannelRef::Username)
            else -> null
        }
    }

    /** The channel's uploads playlist (`UU…` for `UC…`). */
    fun uploadsPlaylist(channelId: String): String = "UU" + channelId.removePrefix("UC")

    /** Parses [raw] as a URI, adding `https://` when the scheme was left off. */
    private fun parse(raw: String): URI? {
        val withScheme = if ("://" in raw) raw else "https://$raw"
        return runCatching { URI(withScheme) }.getOrNull()
            ?.takeIf { it.scheme?.lowercase() == "https" || it.scheme?.lowercase() == "http" }
    }

    private fun query(uri: URI, name: String): String? =
        uri.rawQuery?.split('&')
            ?.map { it.split('=', limit = 2) }
            ?.firstOrNull { it[0] == name }
            ?.getOrNull(1)
            ?.let(::decode)

    private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
}
