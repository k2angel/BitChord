package com.music.bitchord.subsonic

import kotlinx.coroutines.sync.withLock
import java.time.Instant

/**
 * SQLite-backed queue for OpenSubsonic listens that have played locally but
 * have not yet been accepted by the server.
 *
 * The rows double as the local play-count overlay and the optimistic played
 * timestamp (through the effective views in [SubsonicDatabase]). When a row
 * is delivered it is removed in the same transaction that increments the
 * server snapshot and the Replay baseline; when it is rejected it is removed
 * and the overlay simply disappears.
 */
object SubsonicScrobbles {
    @Volatile
    private var database: SubsonicDatabase? = null

    fun init(db: SubsonicDatabase) {
        database = db
    }

    fun enqueue(songId: String, startMs: Long, account: String): Boolean {
        val db = database ?: return false
        if (songId.isBlank() || startMs <= 0L || account.isBlank()) return false
        val playedIso = Instant.ofEpochMilli(startMs).toString()
        return db.enqueuePendingPlay(songId, startMs, account, playedIso)
    }

    fun pendingCount(account: String? = null): Int = database?.pendingPlayCount(account) ?: 0

    fun due(account: String, nowMs: Long): List<PendingSubsonicPlay> =
        database?.duePendingPlays(account, nowMs).orEmpty()

    fun markTransient(
        play: PendingSubsonicPlay,
        attempts: Int,
        nextAttemptAtMs: Long,
        lastError: String?,
    ) {
        database?.markPendingPlayTransient(
            play.songId,
            play.startMs,
            play.account,
            attempts,
            nextAttemptAtMs,
            lastError,
        )
    }

    fun discard(play: PendingSubsonicPlay): Boolean =
        database?.deletePendingPlay(play.songId, play.startMs, play.account) ?: false

    fun discardForeign(account: String): Int =
        database?.discardForeignPendingPlays(account) ?: 0

    fun clearAll(): Int = database?.clearPendingPlays() ?: 0

    fun resetBackoff(account: String): Int =
        database?.resetPendingPlayBackoff(account) ?: 0

    /**
     * Folds an accepted listen into the local snapshot and Replay baseline.
     * Serialized with the full-sync swap so both see one consistent generation.
     */
    suspend fun complete(play: PendingSubsonicPlay, serverUrl: String): Boolean =
        SubsonicSyncGate.mutex.withLock {
            database?.confirmPendingPlay(
                account = play.account,
                serverUrl = serverUrl,
                songId = play.songId,
                startMs = play.startMs,
            ) ?: false
        }
}
