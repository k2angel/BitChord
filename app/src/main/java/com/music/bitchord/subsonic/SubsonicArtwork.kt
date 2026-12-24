package com.music.bitchord.subsonic

import android.database.sqlite.SQLiteDatabase

/** Local snapshot-backed artwork URLs for non-player surfaces such as Replay. */
object SubsonicArtwork {
    private var database: SubsonicDatabase? = null

    fun init(db: SubsonicDatabase) {
        database = db
    }

    fun artistArtworkUrl(artistId: String?): String? {
        if (artistId.isNullOrBlank() || !SubsonicConfig.isConfigured) return null
        val db = database ?: return null
        val coverArtId = runCatching {
            db.read { sqlite, generation ->
                if (generation <= 0L) return@read null
                sqlite.rawQuery(
                    "SELECT coverArt FROM artists WHERE generation=? AND id=?",
                    arrayOf(generation.toString(), artistId),
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }
        }.getOrNull()
        return SubsonicConfig.coverUrl(coverArtId)
    }
}
