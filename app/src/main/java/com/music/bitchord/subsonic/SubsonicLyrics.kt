package com.music.bitchord.subsonic

import com.music.bitchord.data.lyrics.LyricLine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Reads OpenSubsonic's structured lyrics from `getLyricsBySongId`. */
object SubsonicLyrics {
    suspend fun lyrics(songId: String): List<LyricLine>? {
        if (!SubsonicConfig.isConfigured) return null
        val root = SubsonicApi.getLyricsBySongId(songId) ?: return null
        val structured = root["structuredLyrics"] as? JsonArray ?: return null
        val candidates = structured.mapNotNull { it as? JsonObject }
            .map { obj -> obj.arr("line").mapNotNull(::lineOf) }
            .filter { it.isNotEmpty() }
        if (candidates.isEmpty()) return null
        // Prefer a timed rendition when the server offers both; otherwise take
        // the first non-empty one.
        val chosen = candidates.firstOrNull { lines -> lines.any { it.timeMs > 0L } }
            ?: candidates.first()
        return chosen.ifEmpty { null }
    }

    private fun lineOf(value: kotlinx.serialization.json.JsonElement): LyricLine? {
        return when (value) {
            is JsonPrimitive -> {
                val text = value.contentOrNull ?: return null
                if (text.isBlank()) null else LyricLine(timeMs = 0L, text = text)
            }
            is JsonObject -> {
                val text = value.str("value") ?: value.str("text") ?: ""
                if (text.isBlank()) return null
                val start = value.long("start") ?: 0L
                LyricLine(timeMs = start, text = text)
            }
            else -> null
        }
    }
}
