package com.music.bitchord.playback

import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import com.music.bitchord.data.model.ReplayGain
import java.util.Locale

/**
 * ReplayGain tags from the metadata Media3 already decoded for a local file.
 *
 * Covers ID3v2 `TXXX` frames and Vorbis comments (FLAC, Ogg, Opus), including
 * MP4 freeform keys when the extractor exposes them in that form.
 */
internal fun replayGainFromMetadata(metadata: Metadata?): ReplayGain? {
    if (metadata == null) return null
    var trackGain: Double? = null
    var albumGain: Double? = null
    var trackPeak: Double? = null
    var albumPeak: Double? = null

    for (i in 0 until metadata.length()) {
        val (rawKey, rawValue) = when (val entry = metadata.get(i)) {
            is VorbisComment -> entry.key to entry.value
            is TextInformationFrame -> {
                val key = entry.description?.takeIf { it.isNotBlank() } ?: entry.id
                val value = entry.value?.takeIf { it.isNotBlank() }
                    ?: entry.values.firstOrNull().orEmpty()
                key to value
            }
            else -> continue
        }
        val key = rawKey.trim().uppercase(Locale.ROOT).substringAfterLast(':')
        when (key) {
            "REPLAYGAIN_TRACK_GAIN" -> trackGain = parseGainDb(rawValue) ?: trackGain
            "REPLAYGAIN_ALBUM_GAIN" -> albumGain = parseGainDb(rawValue) ?: albumGain
            "REPLAYGAIN_TRACK_PEAK" -> trackPeak = parsePeak(rawValue) ?: trackPeak
            "REPLAYGAIN_ALBUM_PEAK" -> albumPeak = parsePeak(rawValue) ?: albumPeak
        }
    }
    val gain = ReplayGain(
        trackGainDb = trackGain,
        albumGainDb = albumGain,
        trackPeak = trackPeak,
        albumPeak = albumPeak,
    )
    return gain.takeUnless { it.isEmpty }
}

private val DB_SUFFIX = Regex("""\s*db\s*$""", RegexOption.IGNORE_CASE)

internal fun parseGainDb(raw: String?): Double? =
    raw?.trim()?.replace(DB_SUFFIX, "")?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }

private fun parsePeak(raw: String?): Double? =
    raw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
