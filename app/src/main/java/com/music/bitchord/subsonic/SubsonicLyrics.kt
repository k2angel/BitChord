package com.music.bitchord.subsonic

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.normalizeLyrics
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Reads OpenSubsonic's structured lyrics from `getLyricsBySongId`. */
object SubsonicLyrics {
    suspend fun lyrics(songId: String): List<LyricLine>? {
        if (!SubsonicConfig.isConfigured) return null
        return parse(SubsonicApi.getLyricsBySongId(songId))
    }

    /**
     * Turns a `lyricsList` payload into display lines, applying the same
     * instrumental pass as the external providers: note-only lines become
     * breaks, timed blank lines stay gaps, and an instrumental notice or an
     * all-gap answer is no lyrics so the caller falls through to the next
     * source.
     */
    internal fun parse(root: JsonObject?): List<LyricLine>? {
        val structured = root?.get("structuredLyrics") as? JsonArray ?: return null
        val candidates = structured.mapNotNull { it as? JsonObject }
            .mapNotNull { obj ->
                val parsed = candidateOf(obj) ?: return@mapNotNull null
                val lines = parsed.lines.normalizeLyrics() ?: return@mapNotNull null
                Candidate(lines, parsed.timed)
            }
        if (candidates.isEmpty()) return null
        // Prefer a timed rendition when the server offers both; otherwise take
        // the first non-empty one.
        val chosen = candidates.firstOrNull { it.timed } ?: candidates.first()
        return chosen.lines
    }

    private data class Candidate(val lines: List<LyricLine>, val timed: Boolean)

    private fun candidateOf(obj: JsonObject): Candidate? {
        val lines = obj.arr("line").mapNotNull(::lineOf)
        if (lines.isEmpty()) return null
        val timed = obj.bool("synced") == true || lines.any { it.timeMs > 0L }
        return Candidate(lines, timed)
    }

    private fun lineOf(value: kotlinx.serialization.json.JsonElement): LyricLine? {
        return when (value) {
            is JsonPrimitive -> {
                val text = value.contentOrNull?.trim() ?: return null
                if (text.isEmpty()) null else LyricLine(timeMs = 0L, text = text)
            }
            is JsonObject -> {
                val raw = value.str("value") ?: value.str("text") ?: ""
                val text = raw.trim()
                val start = value.long("start")
                when {
                    text.isNotEmpty() -> LyricLine(timeMs = start ?: 0L, text = text)
                    // A timed blank line is the server's own instrumental break.
                    start != null -> LyricLine(timeMs = start, text = "")
                    else -> null
                }
            }
            else -> null
        }
    }
}
