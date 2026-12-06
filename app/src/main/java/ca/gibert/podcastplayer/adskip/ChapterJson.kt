package ca.gibert.podcastplayer.adskip

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Reads a Podcasting 2.0 JSON chapters file (`{"version": "1.2.0", "chapters": [...]}`). */
object ChapterJson {
    fun parse(json: Json, text: String): List<Chapter> {
        val root = json.parseToJsonElement(text) as? JsonObject ?: return emptyList()
        val chapters = runCatching { root["chapters"]?.jsonArray }.getOrNull() ?: return emptyList()
        return chapters.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val start = runCatching { o["startTime"]?.jsonPrimitive?.doubleOrNull }.getOrNull()
                ?: return@mapNotNull null
            val end = runCatching { o["endTime"]?.jsonPrimitive?.doubleOrNull }.getOrNull()
            val title = runCatching { o["title"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            Chapter((start * 1000).toLong(), end?.let { (it * 1000).toLong() }, title)
        }
    }
}
