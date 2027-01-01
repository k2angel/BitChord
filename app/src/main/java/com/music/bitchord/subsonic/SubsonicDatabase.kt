package com.music.bitchord.subsonic

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.ReplayGain
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class SubSongRow(
    val id: String,
    val title: String,
    val artist: String,
    val artistId: String?,
    val album: String,
    val albumId: String?,
    val coverArt: String?,
    val durationSec: Int,
    val track: Int,
    val disc: Int,
    val year: Int,
    val genre: String,
    val suffix: String,
    val bitRate: Int,
    val size: Long,
    val contentType: String,
    val musicBrainzId: String?,
    val albumMusicBrainzId: String?,
    val starred: Boolean,
    val playCount: Int,
    val created: String?,
    val path: String?,
    val played: String?,
    val comment: String = "",
    val artistCredits: String? = null,
    val replayGain: ReplayGain? = null,
)

data class SubAlbumRow(
    val id: String,
    val name: String,
    val artist: String,
    val artistId: String?,
    val coverArt: String?,
    val musicBrainzId: String?,
    val year: Int,
    val genre: String,
    val songCount: Int,
    val duration: Int,
    val created: String?,
    val starred: Boolean,
    val releaseDate: String? = null,
    val label: String? = null,
    val releaseTypes: String = "",
    val playCount: Int = 0,
    val artistCredits: String? = null,
)

data class SubArtistRow(
    val id: String,
    val name: String,
    val sortName: String,
    val coverArt: String?,
    val musicBrainzId: String?,
    val albumCount: Int,
    val starred: Boolean,
    val biography: String? = null,
    val similarArtists: String? = null,
)

data class PendingSubsonicPlay(
    val songId: String,
    val startMs: Long,
    val account: String,
    val playedIso: String,
    val attempts: Int,
    val nextAttemptAtMs: Long,
    val lastError: String?,
)

data class SubPlaylistRow(
    val id: String,
    val name: String,
    val comment: String,
    val owner: String,
    val public: Boolean,
    val songCount: Int,
    val duration: Int,
    val coverArt: String?,
    val created: String?,
    val changed: String?,
)

/** Local SQLite snapshot of the Subsonic library, with generation-based atomic sync. */
class SubsonicDatabase(context: Context) : SQLiteOpenHelper(context, NAME, null, VERSION) {

    private val lock = ReentrantLock()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL(
            """CREATE TABLE songs(
                generation INTEGER NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL,
                artist TEXT NOT NULL, artistId TEXT, album TEXT NOT NULL, albumId TEXT,
                coverArt TEXT, duration INTEGER NOT NULL, track INTEGER NOT NULL,
                disc INTEGER NOT NULL, year INTEGER NOT NULL, genre TEXT NOT NULL,
                suffix TEXT NOT NULL, bitRate INTEGER NOT NULL, size INTEGER NOT NULL,
                contentType TEXT NOT NULL, musicBrainzId TEXT, albumMusicBrainzId TEXT,
                starred INTEGER NOT NULL DEFAULT 0, playCount INTEGER NOT NULL DEFAULT 0,
                created TEXT, path TEXT, played TEXT, comment TEXT NOT NULL DEFAULT '',
                artistCredits TEXT,
                replayGainTrack REAL, replayGainAlbum REAL,
                replayGainTrackPeak REAL, replayGainAlbumPeak REAL,
                replayGainBase REAL, replayGainFallback REAL,
                PRIMARY KEY(generation, id))""",
        )
        db.execSQL(
            """CREATE TABLE albums(
                generation INTEGER NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL,
                artist TEXT NOT NULL, artistId TEXT, coverArt TEXT, musicBrainzId TEXT,
                year INTEGER NOT NULL, genre TEXT NOT NULL, songCount INTEGER NOT NULL,
                duration INTEGER NOT NULL, created TEXT, starred INTEGER NOT NULL DEFAULT 0,
                releaseDate TEXT, label TEXT, releaseTypes TEXT NOT NULL DEFAULT '',
                playCount INTEGER NOT NULL DEFAULT 0, artistCredits TEXT,
                PRIMARY KEY(generation, id))""",
        )
        db.execSQL(
            """CREATE TABLE artists(
                generation INTEGER NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL,
                sortName TEXT NOT NULL, coverArt TEXT, musicBrainzId TEXT,
                albumCount INTEGER NOT NULL, starred INTEGER NOT NULL DEFAULT 0,
                biography TEXT, similarArtists TEXT,
                PRIMARY KEY(generation, id))""",
        )
        db.execSQL(
            """CREATE TABLE playlists(
                generation INTEGER NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL,
                comment TEXT NOT NULL, owner TEXT NOT NULL, public INTEGER NOT NULL,
                songCount INTEGER NOT NULL, duration INTEGER NOT NULL, coverArt TEXT,
                created TEXT, changed TEXT, PRIMARY KEY(generation, id))""",
        )
        db.execSQL(
            """CREATE TABLE playlist_songs(
                generation INTEGER NOT NULL, playlistId TEXT NOT NULL,
                position INTEGER NOT NULL, songId TEXT NOT NULL,
                PRIMARY KEY(generation, playlistId, position))""",
        )
        db.execSQL(
            """CREATE TABLE subsonic_pending_plays(
                songId TEXT NOT NULL, startMs INTEGER NOT NULL,
                account TEXT NOT NULL, playedIso TEXT NOT NULL,
                attempts INTEGER NOT NULL DEFAULT 0,
                nextAttemptAtMs INTEGER NOT NULL DEFAULT 0,
                lastError TEXT,
                PRIMARY KEY(songId, startMs))""",
        )
        db.execSQL(
            """CREATE TABLE subsonic_replay_baseline(
                server TEXT NOT NULL, songId TEXT NOT NULL, plays INTEGER NOT NULL,
                PRIMARY KEY(server, songId))""",
        )
        db.execSQL("CREATE INDEX idx_songs_gen_album ON songs(generation, albumId)")
        db.execSQL("CREATE INDEX idx_songs_gen_artist ON songs(generation, artistId)")
        db.execSQL("CREATE INDEX idx_songs_gen_genre ON songs(generation, genre)")
        db.execSQL("CREATE INDEX idx_albums_gen_artist ON albums(generation, artistId)")
        db.execSQL("CREATE INDEX idx_playlist_songs_gen ON playlist_songs(generation, playlistId, position)")
        db.execSQL("CREATE INDEX idx_pending_plays_start ON subsonic_pending_plays(startMs)")
        createEffectiveViews(db)
        db.execSQL("INSERT OR REPLACE INTO meta(key, value) VALUES('active_generation', '0')")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // Keep the existing snapshot; these columns fill in on the next sync.
            db.execSQL("ALTER TABLE albums ADD COLUMN releaseDate TEXT")
            db.execSQL("ALTER TABLE albums ADD COLUMN label TEXT")
            db.execSQL("ALTER TABLE albums ADD COLUMN releaseTypes TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE artists ADD COLUMN biography TEXT")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE albums ADD COLUMN playCount INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE songs ADD COLUMN comment TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 5) {
            // Keep the snapshot: credits fill in on the next sync, and existing
            // single-artist rows fall back to artist / artistId until then.
            db.execSQL("ALTER TABLE songs ADD COLUMN artistCredits TEXT")
            db.execSQL("ALTER TABLE albums ADD COLUMN artistCredits TEXT")
        }
        if (oldVersion < 6) {
            // Some LMS rows carry scanner dumps (APIC blocks) in comment,
            // megabytes long. One such row overflowed the CursorWindow for
            // whole-table reads such as the label page and aborted the cursor.
            db.execSQL(
                "UPDATE songs SET comment = substr(comment, 1, $SUBSONIC_COMMENT_LIMIT) " +
                    "WHERE length(comment) > $SUBSONIC_COMMENT_LIMIT",
            )
        }
        if (oldVersion < 7) {
            // OpenSubsonic getArtistInfo2 similarArtist list, filled next sync.
            db.execSQL("ALTER TABLE artists ADD COLUMN similarArtists TEXT")
        }
        if (oldVersion < 8) {
            db.execSQL(
                """CREATE TABLE subsonic_pending_plays(
                    songId TEXT NOT NULL, startMs INTEGER NOT NULL,
                    account TEXT NOT NULL, playedIso TEXT NOT NULL,
                    attempts INTEGER NOT NULL DEFAULT 0,
                    nextAttemptAtMs INTEGER NOT NULL DEFAULT 0,
                    lastError TEXT,
                    PRIMARY KEY(songId, startMs))""",
            )
            db.execSQL(
                """CREATE TABLE subsonic_replay_baseline(
                    server TEXT NOT NULL, songId TEXT NOT NULL, plays INTEGER NOT NULL,
                    PRIMARY KEY(server, songId))""",
            )
            db.execSQL("CREATE INDEX idx_pending_plays_start ON subsonic_pending_plays(startMs)")
        }
        if (oldVersion < 9) {
            // OpenSubsonic ReplayGain fields, filled on the next sync.
            db.execSQL("ALTER TABLE songs ADD COLUMN replayGainTrack REAL")
            db.execSQL("ALTER TABLE songs ADD COLUMN replayGainAlbum REAL")
            db.execSQL("ALTER TABLE songs ADD COLUMN replayGainTrackPeak REAL")
            db.execSQL("ALTER TABLE songs ADD COLUMN replayGainAlbumPeak REAL")
            db.execSQL("ALTER TABLE songs ADD COLUMN replayGainBase REAL")
            db.execSQL("ALTER TABLE songs ADD COLUMN replayGainFallback REAL")
        }
        if (oldVersion < 10) {
            // Album play count now follows LMS (minimum track play count).
            createEffectiveViews(db)
        }
    }

    /**
     * Read-side views that add the pending scrobble queue to the server
     * snapshot. Keeping this in SQL means every list, sort and detail page
     * sees the same play count and last-played time without special cases.
     */
    private fun createEffectiveViews(db: SQLiteDatabase) {
        db.execSQL("DROP VIEW IF EXISTS albums_effective")
        db.execSQL("DROP VIEW IF EXISTS songs_effective")
        db.execSQL(
            """CREATE VIEW songs_effective AS
            SELECT s.generation, s.id, s.title, s.artist, s.artistId,
                s.album, s.albumId, s.coverArt, s.duration, s.track, s.disc,
                s.year, s.genre, s.suffix, s.bitRate, s.size, s.contentType,
                s.musicBrainzId, s.albumMusicBrainzId, s.starred,
                s.playCount + COALESCE(p.pendingCount, 0) AS playCount,
                s.created, s.path,
                CASE
                    WHEN p.pendingPlayedIso IS NOT NULL
                        AND COALESCE(julianday(s.played), 0) < julianday(p.pendingPlayedIso)
                    THEN p.pendingPlayedIso
                    ELSE s.played
                END AS played,
                s.comment, s.artistCredits,
                s.replayGainTrack, s.replayGainAlbum,
                s.replayGainTrackPeak, s.replayGainAlbumPeak,
                s.replayGainBase, s.replayGainFallback
            FROM songs s
            LEFT JOIN (
                SELECT p.songId, COUNT(*) AS pendingCount,
                    (
                        SELECT p2.playedIso FROM subsonic_pending_plays p2
                        WHERE p2.songId = p.songId
                        ORDER BY p2.startMs DESC LIMIT 1
                    ) AS pendingPlayedIso
                FROM subsonic_pending_plays p
                GROUP BY p.songId
            ) p ON p.songId = s.id""",
        )
        db.execSQL(
            """CREATE VIEW albums_effective AS
            SELECT a.generation, a.id, a.name, a.artist, a.artistId,
                a.coverArt, a.musicBrainzId, a.year, a.genre, a.songCount,
                a.duration, a.created, a.starred, a.releaseDate, a.label,
                a.releaseTypes,
                COALESCE((
                    SELECT MIN(se.playCount)
                    FROM songs_effective se
                    WHERE se.generation = a.generation AND se.albumId = a.id
                ), 0) AS playCount,
                a.artistCredits
            FROM albums a""",
        )
    }

    /**
     * The album's own display credit from the active snapshot, used by Replay
     * for compilation albums whose tracks credit individual artists.
     */
    fun albumArtist(albumId: String?): String? {
        if (albumId.isNullOrBlank()) return null
        return read { db, generation ->
            if (generation <= 0L) return@read null
            db.rawQuery(
                "SELECT artist, artistCredits FROM albums WHERE generation=? AND id=? LIMIT 1",
                arrayOf(generation.toString(), albumId),
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@read null
                val artist = cursor.getString(0)?.trim().orEmpty()
                if (artist.isNotEmpty()) return@read artist
                decodeArtistCredits(cursor.getString(1))
                    .joinToString(", ") { it.name }
                    .takeIf { it.isNotBlank() }
            }
        }
    }

    fun activeGeneration(): Long = lock.withLock {
        readableDatabase.rawQuery("SELECT value FROM meta WHERE key='active_generation'", null).use { c ->
            if (c.moveToFirst()) c.getString(0).toLongOrNull() ?: 0L else 0L
        }
    }

    fun hasSnapshot(): Boolean = activeGeneration() > 0L

    fun snapshotServer(): String = lock.withLock {
        readableDatabase.rawQuery("SELECT value FROM meta WHERE key='server'", null).use { c ->
            if (c.moveToFirst()) c.getString(0).orEmpty() else ""
        }
    }

    fun clearSnapshot() {
        lock.withLock {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.execSQL("DELETE FROM subsonic_pending_plays")
                listOf("playlist_songs", "playlists", "artists", "albums", "songs").forEach { table ->
                    db.delete(table, null, null)
                }
                db.execSQL("INSERT OR REPLACE INTO meta(key, value) VALUES('active_generation','0')")
                db.execSQL("INSERT OR REPLACE INTO meta(key, value) VALUES('last_sync','0')")
                db.execSQL("INSERT OR REPLACE INTO meta(key, value) VALUES('server','')")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun lastSyncAt(): Long = lock.withLock {
        readableDatabase.rawQuery("SELECT value FROM meta WHERE key='last_sync'", null).use { c ->
            if (c.moveToFirst()) c.getString(0).toLongOrNull() ?: 0L else 0L
        }
    }

    // ---- Pending scrobble queue ---------------------------------------------

    fun enqueuePendingPlay(
        songId: String,
        startMs: Long,
        account: String,
        playedIso: String,
    ): Boolean {
        if (songId.isBlank() || startMs <= 0L || account.isBlank()) return false
        return lock.withLock {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val values =
                    ContentValues().apply {
                        put("songId", songId)
                        put("startMs", startMs)
                        put("account", account)
                        put("playedIso", playedIso)
                        put("attempts", 0)
                        put("nextAttemptAtMs", 0L)
                        putNull("lastError")
                    }
                val row =
                    db.insertWithOnConflict(
                        "subsonic_pending_plays",
                        null,
                        values,
                        SQLiteDatabase.CONFLICT_IGNORE,
                    )
                if (row != -1L) {
                    db.execSQL(
                        "DELETE FROM subsonic_pending_plays WHERE rowid NOT IN (" +
                            "SELECT rowid FROM subsonic_pending_plays ORDER BY startMs DESC LIMIT $MAX_PENDING_PLAYS)",
                    )
                }
                db.setTransactionSuccessful()
                row != -1L
            } finally {
                db.endTransaction()
            }
        }
    }

    fun pendingPlayCount(account: String? = null): Int =
        lock.withLock {
            val db = readableDatabase
            val sql =
                if (account.isNullOrBlank()) {
                    "SELECT COUNT(*) FROM subsonic_pending_plays"
                } else {
                    "SELECT COUNT(*) FROM subsonic_pending_plays WHERE account=?"
                }
            val args = account?.takeIf { it.isNotBlank() }?.let { arrayOf(it) }
            db.rawQuery(sql, args).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        }

    fun duePendingPlays(account: String, nowMs: Long): List<PendingSubsonicPlay> =
        lock.withLock {
            if (account.isBlank()) return@withLock emptyList()
            readableDatabase.rawQuery(
                """SELECT songId, startMs, account, playedIso, attempts, nextAttemptAtMs, lastError
                FROM subsonic_pending_plays
                WHERE account=? AND nextAttemptAtMs<=?
                ORDER BY startMs ASC""",
                arrayOf(account, nowMs.toString()),
            ).use { c ->
                val out = ArrayList<PendingSubsonicPlay>()
                while (c.moveToNext()) {
                    out +=
                        PendingSubsonicPlay(
                            songId = c.getString(0),
                            startMs = c.getLong(1),
                            account = c.getString(2),
                            playedIso = c.getString(3),
                            attempts = c.getInt(4),
                            nextAttemptAtMs = c.getLong(5),
                            lastError = if (c.isNull(6)) null else c.getString(6),
                        )
                }
                out
            }
        }

    fun markPendingPlayTransient(
        songId: String,
        startMs: Long,
        account: String,
        attempts: Int,
        nextAttemptAtMs: Long,
        lastError: String?,
    ): Boolean =
        lock.withLock {
            val values =
                ContentValues().apply {
                    put("attempts", attempts)
                    put("nextAttemptAtMs", nextAttemptAtMs)
                    if (lastError == null) putNull("lastError") else put("lastError", lastError)
                }
            writableDatabase.update(
                "subsonic_pending_plays",
                values,
                "songId=? AND startMs=? AND account=?",
                arrayOf(songId, startMs.toString(), account),
            ) > 0
        }

    fun deletePendingPlay(songId: String, startMs: Long, account: String): Boolean =
        lock.withLock {
            writableDatabase.delete(
                "subsonic_pending_plays",
                "songId=? AND startMs=? AND account=?",
                arrayOf(songId, startMs.toString(), account),
            ) > 0
        }

    /** Drops rows that do not belong to [account], e.g. after a server switch. */
    fun discardForeignPendingPlays(account: String): Int =
        lock.withLock {
            if (account.isBlank()) {
                writableDatabase.delete("subsonic_pending_plays", null, null)
            } else {
                writableDatabase.delete(
                    "subsonic_pending_plays",
                    "account<>?",
                    arrayOf(account),
                )
            }
        }

    fun clearPendingPlays(): Int =
        lock.withLock { writableDatabase.delete("subsonic_pending_plays", null, null) }

    fun resetPendingPlayBackoff(account: String): Int =
        lock.withLock {
            val values =
                ContentValues().apply {
                    put("attempts", 0)
                    put("nextAttemptAtMs", 0L)
                    putNull("lastError")
                }
            writableDatabase.update(
                "subsonic_pending_plays",
                values,
                "account=? AND (attempts>0 OR nextAttemptAtMs>0 OR lastError IS NOT NULL)",
                arrayOf(account),
            )
        }

    /**
     * Removes one pending row and folds its listen into the local snapshot and
     * the Replay import baseline in one transaction. The delete is the
     * idempotency gate: a duplicate callback finds no row and changes nothing.
     */
    fun confirmPendingPlay(
        account: String,
        serverUrl: String,
        songId: String,
        startMs: Long,
    ): Boolean =
        lock.withLock {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val removed =
                    db.delete(
                        "subsonic_pending_plays",
                        "songId=? AND startMs=? AND account=?",
                        arrayOf(songId, startMs.toString(), account),
                    )
                if (removed <= 0) {
                    db.setTransactionSuccessful()
                    return@withLock false
                }
                db.execSQL(
                    "INSERT OR IGNORE INTO subsonic_replay_baseline(server, songId, plays) VALUES(?, ?, 0)",
                    arrayOf(serverUrl, songId),
                )
                db.execSQL(
                    "UPDATE subsonic_replay_baseline SET plays=plays+1 WHERE server=? AND songId=?",
                    arrayOf(serverUrl, songId),
                )
                val generation = metaValue(db, "active_generation")?.toLongOrNull() ?: 0L
                val snapshotServer = metaValue(db, "server").orEmpty()
                if (generation > 0L && snapshotServer == serverUrl) {
                    val playedIso = java.time.Instant.ofEpochMilli(startMs).toString()
                    db.execSQL(
                        """UPDATE songs
                        SET playCount=COALESCE(playCount,0)+1,
                            played=CASE
                                WHEN COALESCE(julianday(played),0)<julianday(?) THEN ?
                                ELSE played
                            END
                        WHERE generation=? AND id=?""",
                        arrayOf(playedIso, playedIso, generation.toString(), songId),
                    )
                    db.execSQL(
                        """UPDATE albums
                        SET playCount=COALESCE(playCount,0)+1
                        WHERE generation=? AND id=(
                            SELECT albumId FROM songs
                            WHERE generation=? AND id=? AND albumId IS NOT NULL
                        )""",
                        arrayOf(generation.toString(), generation.toString(), songId),
                    )
                }
                db.setTransactionSuccessful()
                true
            } finally {
                db.endTransaction()
            }
        }

    private fun metaValue(db: SQLiteDatabase, key: String): String? =
        db.rawQuery("SELECT value FROM meta WHERE key=?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    // ---- Replay import baseline ---------------------------------------------

    fun importLegacyBaselines(entries: List<Triple<String, String, Int>>) {
        if (entries.isEmpty()) return
        lock.withLock {
            val db = writableDatabase
            db.beginTransaction()
            try {
                entries.forEach { (server, songId, plays) ->
                    if (server.isBlank() || songId.isBlank() || plays <= 0) return@forEach
                    db.execSQL(
                        "INSERT OR IGNORE INTO subsonic_replay_baseline(server, songId, plays) VALUES(?, ?, ?)",
                        arrayOf(server, songId, plays.toString()),
                    )
                    db.execSQL(
                        "UPDATE subsonic_replay_baseline SET plays=MAX(plays, ?) WHERE server=? AND songId=?",
                        arrayOf(plays.toString(), server, songId),
                    )
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun replayBaselines(server: String): Map<String, Int> =
        lock.withLock {
            val out = HashMap<String, Int>()
            readableDatabase.rawQuery(
                "SELECT songId, plays FROM subsonic_replay_baseline WHERE server=?",
                arrayOf(server),
            ).use { c ->
                while (c.moveToNext()) out[c.getString(0)] = c.getInt(1)
            }
            out
        }

    fun setReplayBaseline(server: String, songId: String, plays: Int) {
        lock.withLock {
            writableDatabase.execSQL(
                "INSERT OR REPLACE INTO subsonic_replay_baseline(server, songId, plays) VALUES(?, ?, ?)",
                arrayOf(server, songId, plays.toString()),
            )
        }
    }

    fun nextGeneration(): Long {
        val next = System.currentTimeMillis()
        return if (next <= activeGeneration()) activeGeneration() + 1 else next
    }

    fun stageStart(generation: Long) {
        lock.withLock {
            writableDatabase.delete("playlist_songs", "generation=?", arrayOf(generation.toString()))
            listOf("playlists", "artists", "albums", "songs").forEach { table ->
                writableDatabase.delete(table, "generation=?", arrayOf(generation.toString()))
            }
        }
    }

    fun stageBatch(generation: Long, block: (SQLiteDatabase) -> Unit) {
        lock.withLock {
            val db = writableDatabase
            db.beginTransaction()
            try {
                block(db)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun insertSongs(db: SQLiteDatabase, generation: Long, rows: List<SubSongRow>, replace: Boolean = true) {
        if (rows.isEmpty()) return
        val sql = """INSERT OR ${if (replace) "REPLACE" else "IGNORE"} INTO songs(
            generation,id,title,artist,artistId,album,albumId,coverArt,duration,track,disc,
            year,genre,suffix,bitRate,size,contentType,musicBrainzId,albumMusicBrainzId,
            starred,playCount,created,path,played,comment,artistCredits,
            replayGainTrack,replayGainAlbum,replayGainTrackPeak,replayGainAlbumPeak,
            replayGainBase,replayGainFallback
        ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"""
        val stmt = db.compileStatement(sql)
        try {
            rows.forEach { r ->
                stmt.clearBindings()
                stmt.bindLong(1, generation)
                stmt.bindString(2, r.id)
                stmt.bindString(3, r.title)
                stmt.bindString(4, r.artist)
                bindNullable(stmt, 5, r.artistId)
                stmt.bindString(6, r.album)
                bindNullable(stmt, 7, r.albumId)
                bindNullable(stmt, 8, r.coverArt)
                stmt.bindLong(9, r.durationSec.toLong())
                stmt.bindLong(10, r.track.toLong())
                stmt.bindLong(11, r.disc.toLong())
                stmt.bindLong(12, r.year.toLong())
                stmt.bindString(13, r.genre)
                stmt.bindString(14, r.suffix)
                stmt.bindLong(15, r.bitRate.toLong())
                stmt.bindLong(16, r.size)
                stmt.bindString(17, r.contentType)
                bindNullable(stmt, 18, r.musicBrainzId)
                bindNullable(stmt, 19, r.albumMusicBrainzId)
                stmt.bindLong(20, if (r.starred) 1 else 0)
                stmt.bindLong(21, r.playCount.toLong())
                bindNullable(stmt, 22, r.created)
                bindNullable(stmt, 23, r.path)
                bindNullable(stmt, 24, r.played)
                stmt.bindString(25, r.comment.take(SUBSONIC_COMMENT_LIMIT))
                bindNullable(stmt, 26, r.artistCredits)
                val gain = r.replayGain
                bindNullable(stmt, 27, gain?.trackGainDb)
                bindNullable(stmt, 28, gain?.albumGainDb)
                bindNullable(stmt, 29, gain?.trackPeak)
                bindNullable(stmt, 30, gain?.albumPeak)
                bindNullable(stmt, 31, gain?.baseGainDb)
                bindNullable(stmt, 32, gain?.fallbackGainDb)
                stmt.executeInsert()
            }
        } finally {
            stmt.close()
        }
    }

    fun insertAlbums(db: SQLiteDatabase, generation: Long, rows: List<SubAlbumRow>, replace: Boolean = true) {
        if (rows.isEmpty()) return
        val stmt = db.compileStatement(
            """INSERT OR ${if (replace) "REPLACE" else "IGNORE"} INTO albums(
                generation,id,name,artist,artistId,coverArt,musicBrainzId,year,genre,
                songCount,duration,created,starred,releaseDate,label,releaseTypes,playCount,
                artistCredits)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
        )
        try {
            rows.forEach { r ->
                stmt.clearBindings()
                stmt.bindLong(1, generation)
                stmt.bindString(2, r.id)
                stmt.bindString(3, r.name)
                stmt.bindString(4, r.artist)
                bindNullable(stmt, 5, r.artistId)
                bindNullable(stmt, 6, r.coverArt)
                bindNullable(stmt, 7, r.musicBrainzId)
                stmt.bindLong(8, r.year.toLong())
                stmt.bindString(9, r.genre)
                stmt.bindLong(10, r.songCount.toLong())
                stmt.bindLong(11, r.duration.toLong())
                bindNullable(stmt, 12, r.created)
                stmt.bindLong(13, if (r.starred) 1 else 0)
                bindNullable(stmt, 14, r.releaseDate)
                bindNullable(stmt, 15, r.label)
                stmt.bindString(16, r.releaseTypes)
                stmt.bindLong(17, r.playCount.toLong())
                bindNullable(stmt, 18, r.artistCredits)
                stmt.executeInsert()
            }
        } finally {
            stmt.close()
        }
    }

    fun insertArtists(db: SQLiteDatabase, generation: Long, rows: List<SubArtistRow>, replace: Boolean = true) {
        if (rows.isEmpty()) return
        val stmt = db.compileStatement(
            """INSERT OR ${if (replace) "REPLACE" else "IGNORE"} INTO artists(
                generation,id,name,sortName,coverArt,musicBrainzId,albumCount,starred,biography,
                similarArtists)
                VALUES(?,?,?,?,?,?,?,?,?,?)""",
        )
        try {
            rows.forEach { r ->
                stmt.clearBindings()
                stmt.bindLong(1, generation)
                stmt.bindString(2, r.id)
                stmt.bindString(3, r.name)
                stmt.bindString(4, r.sortName)
                bindNullable(stmt, 5, r.coverArt)
                bindNullable(stmt, 6, r.musicBrainzId)
                stmt.bindLong(7, r.albumCount.toLong())
                stmt.bindLong(8, if (r.starred) 1 else 0)
                bindNullable(stmt, 9, r.biography)
                bindNullable(stmt, 10, r.similarArtists)
                stmt.executeInsert()
            }
        } finally {
            stmt.close()
        }
    }

    fun insertPlaylists(db: SQLiteDatabase, generation: Long, rows: List<SubPlaylistRow>) {
        if (rows.isEmpty()) return
        val stmt = db.compileStatement(
            """INSERT OR REPLACE INTO playlists(
                generation,id,name,comment,owner,public,songCount,duration,coverArt,created,changed)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
        )
        try {
            rows.forEach { r ->
                stmt.clearBindings()
                stmt.bindLong(1, generation)
                stmt.bindString(2, r.id)
                stmt.bindString(3, r.name)
                stmt.bindString(4, r.comment)
                stmt.bindString(5, r.owner)
                stmt.bindLong(6, if (r.public) 1 else 0)
                stmt.bindLong(7, r.songCount.toLong())
                stmt.bindLong(8, r.duration.toLong())
                bindNullable(stmt, 9, r.coverArt)
                bindNullable(stmt, 10, r.created)
                bindNullable(stmt, 11, r.changed)
                stmt.executeInsert()
            }
        } finally {
            stmt.close()
        }
    }

    fun insertPlaylistSongs(db: SQLiteDatabase, generation: Long, playlistId: String, songIds: List<String>) {
        db.delete("playlist_songs", "generation=? AND playlistId=?", arrayOf(generation.toString(), playlistId))
        if (songIds.isEmpty()) return
        val stmt = db.compileStatement(
            "INSERT OR REPLACE INTO playlist_songs(generation,playlistId,position,songId) VALUES(?,?,?,?)",
        )
        try {
            songIds.forEachIndexed { index, songId ->
                stmt.clearBindings()
                stmt.bindLong(1, generation)
                stmt.bindString(2, playlistId)
                stmt.bindLong(3, index.toLong())
                stmt.bindString(4, songId)
                stmt.executeInsert()
            }
        } finally {
            stmt.close()
        }
    }

    fun markStarred(generation: Long, songIds: Set<String>, albumIds: Set<String>, artistIds: Set<String>) {
        stageBatch(generation) { db ->
            songIds.forEach { id ->
                db.execSQL("UPDATE songs SET starred=1 WHERE generation=? AND id=?", arrayOf(generation.toString(), id))
            }
            albumIds.forEach { id ->
                db.execSQL("UPDATE albums SET starred=1 WHERE generation=? AND id=?", arrayOf(generation.toString(), id))
            }
            artistIds.forEach { id ->
                db.execSQL("UPDATE artists SET starred=1 WHERE generation=? AND id=?", arrayOf(generation.toString(), id))
            }
        }
    }

    fun commitGeneration(generation: Long, serverUrl: String) {
        lock.withLock {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val values = ContentValues().apply {
                    put("key", "active_generation")
                    put("value", generation.toString())
                }
                db.insertWithOnConflict("meta", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                val last = ContentValues().apply {
                    put("key", "last_sync")
                    put("value", System.currentTimeMillis().toString())
                }
                db.insertWithOnConflict("meta", null, last, SQLiteDatabase.CONFLICT_REPLACE)
                val server = ContentValues().apply {
                    put("key", "server")
                    put("value", serverUrl)
                }
                db.insertWithOnConflict("meta", null, server, SQLiteDatabase.CONFLICT_REPLACE)
                listOf("playlist_songs", "playlists", "artists", "albums", "songs").forEach { table ->
                    db.delete(table, "generation<>?", arrayOf(generation.toString()))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun abortGeneration(generation: Long) {
        lock.withLock {
            val db = writableDatabase
            listOf("playlist_songs", "playlists", "artists", "albums", "songs").forEach { table ->
                db.delete(table, "generation=?", arrayOf(generation.toString()))
            }
        }
    }

    private fun readableGeneration(): Long =
        if (SubsonicConfig.isConfigured && snapshotServer() == SubsonicConfig.baseUrl) activeGeneration() else 0L

    fun <T> read(block: (SQLiteDatabase, Long) -> T): T = lock.withLock {
        val gen = readableGeneration()
        block(readableDatabase, gen)
    }

    fun <T> write(block: (SQLiteDatabase, Long) -> T): T = lock.withLock {
        val db = writableDatabase
        val gen = readableGeneration()
        db.beginTransaction()
        try {
            val result = block(db, gen)
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    private fun bindNullable(stmt: android.database.sqlite.SQLiteStatement, index: Int, value: String?) {
        if (value == null) stmt.bindNull(index) else stmt.bindString(index, value)
    }

    private fun bindNullable(stmt: android.database.sqlite.SQLiteStatement, index: Int, value: Double?) {
        if (value == null) stmt.bindNull(index) else stmt.bindDouble(index, value)
    }

    companion object {
        private const val NAME = "subsonic_library.db"
        private const val VERSION = 10
        private const val MAX_PENDING_PLAYS = 500
    }
}

/** Longest comment kept from a server row; LMS can emit image metadata here. */
internal const val SUBSONIC_COMMENT_LIMIT = 1000

internal fun encodeArtistCredits(artists: List<ArtistRef>): String? {
    if (artists.isEmpty()) return null
    val array = JSONArray()
    artists.forEach { artist ->
        val item = JSONObject()
        item.put("id", artist.browseId ?: "")
        item.put("name", artist.name)
        array.put(item)
    }
    return array.toString()
}

internal fun decodeArtistCredits(raw: String?): List<ArtistRef> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val name = item.optString("name").trim()
                if (name.isBlank()) continue
                val id = item.optString("id").takeIf { it.isNotBlank() }
                add(ArtistRef(name, id))
            }
        }
    }.getOrDefault(emptyList())
}

internal fun Cursor.toSongRow(): SubSongRow = SubSongRow(
    id = getString(getColumnIndexOrThrow("id")),
    title = getString(getColumnIndexOrThrow("title")),
    artist = getString(getColumnIndexOrThrow("artist")),
    artistId = getStringOrNull("artistId"),
    album = getString(getColumnIndexOrThrow("album")),
    albumId = getStringOrNull("albumId"),
    coverArt = getStringOrNull("coverArt"),
    durationSec = getInt(getColumnIndexOrThrow("duration")),
    track = getInt(getColumnIndexOrThrow("track")),
    disc = getInt(getColumnIndexOrThrow("disc")),
    year = getInt(getColumnIndexOrThrow("year")),
    genre = getString(getColumnIndexOrThrow("genre")),
    suffix = getString(getColumnIndexOrThrow("suffix")),
    bitRate = getInt(getColumnIndexOrThrow("bitRate")),
    size = getLong(getColumnIndexOrThrow("size")),
    contentType = getString(getColumnIndexOrThrow("contentType")),
    musicBrainzId = getStringOrNull("musicBrainzId"),
    albumMusicBrainzId = getStringOrNull("albumMusicBrainzId"),
    starred = getInt(getColumnIndexOrThrow("starred")) != 0,
    playCount = getInt(getColumnIndexOrThrow("playCount")),
    created = getStringOrNull("created"),
    path = getStringOrNull("path"),
    played = getStringOrNull("played"),
    comment = getStringOrNull("comment").orEmpty(),
    artistCredits = getStringOrNull("artistCredits"),
    replayGain = ReplayGain(
        trackGainDb = getDoubleOrNull("replayGainTrack"),
        albumGainDb = getDoubleOrNull("replayGainAlbum"),
        trackPeak = getDoubleOrNull("replayGainTrackPeak"),
        albumPeak = getDoubleOrNull("replayGainAlbumPeak"),
        baseGainDb = getDoubleOrNull("replayGainBase"),
        fallbackGainDb = getDoubleOrNull("replayGainFallback"),
    ).takeUnless { it.isEmpty },
)

internal fun Cursor.toAlbumRow(): SubAlbumRow = SubAlbumRow(
    id = getString(getColumnIndexOrThrow("id")),
    name = getString(getColumnIndexOrThrow("name")),
    artist = getString(getColumnIndexOrThrow("artist")),
    artistId = getStringOrNull("artistId"),
    coverArt = getStringOrNull("coverArt"),
    musicBrainzId = getStringOrNull("musicBrainzId"),
    year = getInt(getColumnIndexOrThrow("year")),
    genre = getString(getColumnIndexOrThrow("genre")),
    songCount = getInt(getColumnIndexOrThrow("songCount")),
    duration = getInt(getColumnIndexOrThrow("duration")),
    created = getStringOrNull("created"),
    starred = getInt(getColumnIndexOrThrow("starred")) != 0,
    releaseDate = getStringOrNull("releaseDate"),
    label = getStringOrNull("label"),
    releaseTypes = getStringOrNull("releaseTypes").orEmpty(),
    playCount = getInt(getColumnIndexOrThrow("playCount")),
    artistCredits = getStringOrNull("artistCredits"),
)

internal fun Cursor.toArtistRow(): SubArtistRow = SubArtistRow(
    id = getString(getColumnIndexOrThrow("id")),
    name = getString(getColumnIndexOrThrow("name")),
    sortName = getString(getColumnIndexOrThrow("sortName")),
    coverArt = getStringOrNull("coverArt"),
    musicBrainzId = getStringOrNull("musicBrainzId"),
    albumCount = getInt(getColumnIndexOrThrow("albumCount")),
    starred = getInt(getColumnIndexOrThrow("starred")) != 0,
    biography = getStringOrNull("biography"),
    similarArtists = getStringOrNull("similarArtists"),
)

internal fun Cursor.toPlaylistRow(): SubPlaylistRow = SubPlaylistRow(
    id = getString(getColumnIndexOrThrow("id")),
    name = getString(getColumnIndexOrThrow("name")),
    comment = getString(getColumnIndexOrThrow("comment")),
    owner = getString(getColumnIndexOrThrow("owner")),
    public = getInt(getColumnIndexOrThrow("public")) != 0,
    songCount = getInt(getColumnIndexOrThrow("songCount")),
    duration = getInt(getColumnIndexOrThrow("duration")),
    coverArt = getStringOrNull("coverArt"),
    created = getStringOrNull("created"),
    changed = getStringOrNull("changed"),
)

internal fun Cursor.getStringOrNull(column: String): String? {
    val index = getColumnIndexOrThrow(column)
    return if (isNull(index)) null else getString(index)
}

internal fun Cursor.getDoubleOrNull(column: String): Double? {
    val index = getColumnIndexOrThrow(column)
    return if (isNull(index)) null else getDouble(index)
}
