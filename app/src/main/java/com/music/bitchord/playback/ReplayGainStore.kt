package com.music.bitchord.playback

import com.music.bitchord.data.model.ReplayGain
import java.util.concurrent.ConcurrentHashMap

/**
 * ReplayGain metadata for tracks currently being played.
 *
 * Populated when a queued [com.music.bitchord.data.model.Song] becomes a
 * MediaItem (OpenSubsonic metadata) and from a local file's parsed tags in the
 * player's format callback. The audio thread only reads this map, so lookups
 * stay lock-free.
 */
object ReplayGainStore {
    private const val MAX_ENTRIES = 4_096
    private val values = ConcurrentHashMap<String, ReplayGain>()

    fun remember(mediaId: String, replayGain: ReplayGain?) {
        if (mediaId.isBlank()) return
        if (replayGain == null || replayGain.isEmpty) {
            values.remove(mediaId)
            return
        }
        values[mediaId] = replayGain
        if (values.size > MAX_ENTRIES) values.clear()
    }

    /** Use for file tags, which should not replace server-provided metadata. */
    fun rememberIfAbsent(mediaId: String, replayGain: ReplayGain?) {
        if (mediaId.isBlank() || replayGain == null || replayGain.isEmpty) return
        values.putIfAbsent(mediaId, replayGain)
        if (values.size > MAX_ENTRIES) values.clear()
    }

    fun get(mediaId: String): ReplayGain? = values[mediaId]

    fun clear() = values.clear()
}

private val ReplayGain.encode: String
    get() = listOf(trackGainDb, albumGainDb, trackPeak, albumPeak, baseGainDb, fallbackGainDb)
        .joinToString("|") { it?.toString().orEmpty() }

internal fun ReplayGain.toExtraString(): String = encode

internal fun replayGainFromExtraString(raw: String?): ReplayGain? {
    if (raw.isNullOrBlank()) return null
    val parts = raw.split('|')
    val values = List(6) { parts.getOrNull(it)?.toDoubleOrNull() }
    val gain = ReplayGain(
        trackGainDb = values[0],
        albumGainDb = values[1],
        trackPeak = values[2],
        albumPeak = values[3],
        baseGainDb = values[4],
        fallbackGainDb = values[5],
    )
    return gain.takeUnless { it.isEmpty }
}
