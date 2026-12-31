package com.music.bitchord.subsonic

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.stats.ListeningStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.OffsetDateTime

/**
 * Mirrors the server's scrobble history into BitChord's local Replay stats.
 *
 * OpenSubsonic has no listen-event log; it exposes each song's aggregate
 * `playCount` and last `played` timestamp. We remember how many server plays
 * have already been imported per song, so later syncs only add the delta.
 * Scrobbles submitted by this app bump the baseline as they succeed, avoiding
 * counting the same listen twice.
 */
object SubsonicReplayImport {
    private const val PREFS = "bitchord_subsonic_replay"
    private lateinit var prefs: SharedPreferences
    private var database: SubsonicDatabase? = null

    fun init(context: Context, db: SubsonicDatabase) {
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        database = db
        // One-time move of the old SharedPreferences baselines into the
        // snapshot database, where a successful scrobble updates them in the
        // same transaction as the pending row and the local play count.
        val legacy =
            prefs.all.mapNotNull { (key, value) ->
                val plays = value as? Int ?: return@mapNotNull null
                val separator = key.lastIndexOf('|')
                if (separator <= 0 || separator >= key.lastIndex || plays <= 0) {
                    return@mapNotNull null
                }
                Triple(key.substring(0, separator), key.substring(separator + 1), plays)
            }
        if (legacy.isNotEmpty()) {
            db.importLegacyBaselines(legacy)
            prefs.edit().clear().apply()
        }
    }

    /**
     * Folds one server-accepted scrobble into both the Replay import baseline
     * and the local snapshot. Returns false for an already consumed row.
     */
    fun completeLocalScrobble(
        songId: String,
        startMs: Long,
        account: String,
    ): Boolean {
        val db = database ?: return false
        if (!SubsonicConfig.isConfigured || songId.isBlank() || startMs <= 0L) return false
        return db.confirmPendingPlay(
            account = account,
            serverUrl = SubsonicConfig.baseUrl,
            songId = songId,
            startMs = startMs,
        )
    }

    suspend fun syncFromSnapshot() {
        SubsonicSyncGate.mutex.withLock { syncFromSnapshotLocked() }
    }

    internal suspend fun syncFromSnapshotLocked() = withContext(Dispatchers.IO) {
        val db = database ?: return@withContext
        if (!SubsonicConfig.isConfigured) return@withContext
        val server = SubsonicConfig.baseUrl
        val baselines = db.replayBaselines(server)
        val rows = db.read { sqlite, generation ->
            if (generation <= 0L) return@read emptyList()
            sqlite.rawQuery(
                """SELECT * FROM songs WHERE generation=? AND (
                    playCount>0 OR (played IS NOT NULL AND played<>'')
                )""",
                arrayOf(generation.toString()),
            ).use { cursor ->
                val out = ArrayList<SubSongRow>()
                while (cursor.moveToNext()) out += cursor.toSongRow()
                out
            }
        }
        if (rows.isEmpty()) return@withContext
        val updated = HashMap<String, Int>()
        var imported = false
        for (row in rows.sortedBy { it.played.orEmpty() }) {
            val serverCount = row.playCount.coerceAtLeast(if (row.played != null) 1 else 0)
            if (serverCount <= 0) continue
            val previous = updated[row.id] ?: baselines[row.id] ?: 0
            // Never lower the baseline: the snapshot can lag local scrobbles
            // submitted since it was synced.
            if (serverCount <= previous) continue
            val delta = serverCount - previous
            if (delta <= 0) continue
            val timestamp = parseTimestamp(row.played) ?: continue
            val durationMs = row.durationSec.coerceAtLeast(0) * 1000L
            ListeningStats.recordAt(
                song = row.toReplaySong(),
                playedMs = durationMs * delta,
                plays = delta,
                timestampMs = timestamp,
            )
            updated[row.id] = serverCount
            db.setReplayBaseline(server, row.id, serverCount)
            imported = true
        }
        if (imported) ListeningStats.flushNow()
    }

    private fun parseTimestamp(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrNull()
    }

    private fun SubSongRow.toReplaySong(): Song {
        val minutes = durationSec / 60
        val seconds = durationSec % 60
        return Song(
            videoId = id,
            title = title.ifBlank { "Unknown title" },
            artist = artist.ifBlank { "Unknown artist" },
            thumbnailUrl = SubsonicConfig.coverUrl(coverArt),
            durationText = if (durationSec > 0) "%d:%02d".format(minutes, seconds) else null,
            artistId = artistId,
            artists = if (artist.isNotBlank()) listOf(ArtistRef(artist, artistId)) else emptyList(),
            albumId = albumId,
            albumName = album.takeIf { it.isNotBlank() },
            trackNumber = track.takeIf { it > 0 },
            albumMusicBrainzId = albumMusicBrainzId,
            coverArtId = coverArt,
            replayGain = replayGain,
        )
    }
}
