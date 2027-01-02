package com.music.bitchord.subsonic

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/** Remembers an extension probe for one configured server. */
internal class SonicSupportCache {
    private var server: String? = null
    private var supported: Boolean? = null

    @Synchronized
    fun get(server: String): Boolean? = if (this.server == server) supported else null

    @Synchronized
    fun put(server: String, supported: Boolean) {
        this.server = server
        this.supported = supported
    }
}

/**
 * OpenSubsonic sonic similarity for Radio and AutoPlay.
 *
 * The server advertises the `sonicSimilarity` extension. Once a definitive
 * extension list has been read, the answer is cached for that server; a
 * failed probe is not cached, so a temporarily unreachable server can answer
 * on a later attempt. Any other failure falls back to the catalogue's local
 * radio heuristic rather than failing the queue.
 */
object SubsonicSonic {
    const val EXTENSION = "sonicSimilarity"
    const val REQUEST_COUNT = 50

    private val support = SonicSupportCache()

    suspend fun similarTracks(songId: String): List<SubSongRow> {
        if (songId.isBlank() || !SubsonicConfig.isConfigured) return emptyList()
        return try {
            if (!isSupported()) return emptyList()
            parseMatches(SubsonicApi.getSonicSimilarTracks(songId, REQUEST_COUNT))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private suspend fun isSupported(): Boolean {
        val server = SubsonicConfig.baseUrl
        support.get(server)?.let { return it }
        val extensions = SubsonicApi.getOpenSubsonicExtensions() ?: return false
        val supported = EXTENSION in extensions
        support.put(server, supported)
        return supported
    }

    /** Parses `sonicMatch` entries in the order the server ranked them. */
    internal fun parseMatches(matches: List<JsonObject>): List<SubSongRow> =
        matches.mapNotNull { match ->
            val entry = match.obj("entry") ?: return@mapNotNull null
            val id = entry.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SubsonicSync.parseSongRow(entry, id, fallbackMbid = null, fallbackGenre = "")
        }

    /**
     * Seed first, then sonically similar tracks in server order, then local
     * radio candidates only while the result is still short of [limit].
     * Sonic candidates are always filtered by [allowedIds] when present.
     */
    internal fun mergeRadioCandidates(
        seed: SubSongRow?,
        sonic: List<SubSongRow>,
        allowedIds: Set<String>?,
        limit: Int,
        local: () -> List<SubSongRow>,
    ): List<SubSongRow> {
        val out = LinkedHashMap<String, SubSongRow>()
        fun add(row: SubSongRow) {
            if (allowedIds != null && row.id !in allowedIds) return
            out.putIfAbsent(row.id, row)
        }
        seed?.let(::add)
        sonic.forEach(::add)
        if (out.size < limit) local().forEach(::add)
        return out.values.take(limit)
    }
}
