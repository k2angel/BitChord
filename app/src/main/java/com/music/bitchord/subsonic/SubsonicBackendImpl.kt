package com.music.bitchord.subsonic

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.music.bitchord.R
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.SubsonicBackend
import com.music.bitchord.data.SongInfo
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.Account
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.download.Downloads
import com.music.bitchord.data.model.AccountChannel
import com.music.bitchord.data.model.ArtistPage
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.DownloadedCollectionInfo
import com.music.bitchord.data.model.HomeFeed
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.KeyedMix
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.LibraryState
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.MoodGenre
import com.music.bitchord.data.model.MoodGenreSection
import com.music.bitchord.data.model.PlaylistPrivacy
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongMenu
import com.music.bitchord.data.model.SubscriptionState
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.WatchTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.util.Base64
import java.util.Locale

/**
 * Local-first OpenSubsonic catalogue backed by the SQLite snapshot written by
 * [SubsonicSync]. Reads never touch the network; writes go to the server
 * through [SubsonicApi] and then mirror into the active snapshot.
 */
class SubsonicBackendImpl(
    private val database: SubsonicDatabase,
    private val context: Context,
) : SubsonicBackend {

    // Always owns catalogue reads so no request can fall through to the
    // removed YouTube backend. An unconfigured/mismatched server simply reads
    // an empty generation until the manual sync commits one.
    override val isConfigured: Boolean
        get() = true

    private suspend fun <T> guard(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    private suspend fun <T> read(block: (SQLiteDatabase, Long) -> T): T =
        withContext(Dispatchers.IO) { database.read(block) }

    private suspend fun <T> write(block: (SQLiteDatabase, Long) -> T): T =
        withContext(Dispatchers.IO) { database.write(block) }

    // ---- Mapping -------------------------------------------------------------

    private fun cover(id: String?): String? = SubsonicConfig.coverUrl(id)

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun releaseTypeLabel(type: String?): String {
        val key = type?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return text(
            when (key) {
                "single" -> R.string.release_type_single
                "ep" -> R.string.release_type_ep
                "compilation" -> R.string.release_type_compilation
                "soundtrack" -> R.string.release_type_soundtrack
                "live" -> R.string.release_type_live
                "remix" -> R.string.release_type_remix
                "mixtape/street", "mixtape" -> R.string.release_type_mixtape
                "dj-mix", "dj mix" -> R.string.release_type_dj_mix
                "other" -> R.string.release_type_other
                else -> R.string.release_type_album
            },
        )
    }

    private fun SubAlbumRow.releaseYearNumber(): Int? =
        releaseDate?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) }?.toIntOrNull()
            ?: year.takeIf { it > 0 }

    private fun SubAlbumRow.releaseYearLabel(): String? =
        releaseYearNumber()?.let { text(R.string.release_year, it) }

    private fun SubAlbumRow.releaseListSubtitle(): String =
        listOfNotNull(
            releaseTypeLabel(primaryReleaseType()),
            artist.takeIf { it.isNotBlank() },
        ).joinToString(" • ")

    /** BitChord/YouTube Music's discography card subtitle: year, or "Single/EP • year". */
    private fun SubAlbumRow.discographySubtitle(): String {
        val type = primaryReleaseType()
        val typeLabel = when (type) {
            "single", "ep" -> releaseTypeLabel(type)
            else -> null
        }
        return listOfNotNull(typeLabel, releaseYearLabel())
            .joinToString(" • ")
            .ifBlank { releaseTypeLabel(type) }
    }

    private fun SubAlbumRow.browseSubtitle(): String =
        listOfNotNull(
            releaseTypeLabel(primaryReleaseType()),
            artistRefs().joinToString(", ") { it.name }.ifBlank { artist }.takeIf { it.isNotBlank() },
            releaseYearLabel(),
        ).joinToString(" • ")

    private fun SubAlbumRow.detailHeaderSubtitle(): String =
        listOfNotNull(
            artist.ifBlank { artistRefs().joinToString(", ") { it.name } }.takeIf { it.isNotBlank() },
            releaseTypeLabel(primaryReleaseType()),
            releaseYearLabel(),
        ).joinToString(" • ")

    private fun albumReleaseOrder(albums: List<SubAlbumRow>): List<SubAlbumRow> =
        albums.sortedWith(
            compareByDescending<SubAlbumRow> { it.releaseSortKey() }
                .thenByDescending { it.name.lowercase(Locale.ROOT) },
        )

    private fun SubAlbumRow.releaseSortKey(): String =
        releaseDate?.take(10)?.trim().orEmpty().ifEmpty {
            year.takeIf { it > 0 }?.toString()?.padStart(4, '0').orEmpty()
        }

    private fun formatDuration(seconds: Int): String? {
        if (seconds <= 0) return null
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    private fun SubSongRow.artistRefs(): List<ArtistRef> {
        val decoded = decodeArtistCredits(artistCredits)
        return if (decoded.isNotEmpty()) {
            decoded
        } else if (artist.isNotBlank()) {
            listOf(ArtistRef(artist, artistId))
        } else {
            emptyList()
        }
    }

    private fun SubSongRow.creditedTo(artistId: String): Boolean =
        decodeArtistCredits(artistCredits).any { it.browseId == artistId }

    private fun SubAlbumRow.artistRefs(): List<ArtistRef> {
        val decoded = decodeArtistCredits(artistCredits)
        return if (decoded.isNotEmpty()) {
            decoded
        } else if (artist.isNotBlank()) {
            listOf(ArtistRef(artist, artistId))
        } else {
            emptyList()
        }
    }

    private fun SubSongRow.toSong(setVideoId: String? = null): Song {
        val credits = artistRefs()
        return Song(
            videoId = id,
            title = title.ifBlank { "Unknown title" },
            artist = artist.ifBlank { "Unknown artist" },
            thumbnailUrl = cover(coverArt),
            durationText = formatDuration(durationSec),
            artistId = artistId ?: credits.firstOrNull()?.browseId,
            artists = credits,
            albumId = albumId,
            albumName = album.takeIf { it.isNotBlank() },
            trackNumber = track.takeIf { it > 0 },
            setVideoId = setVideoId,
            albumMusicBrainzId = albumMusicBrainzId,
            coverArtId = coverArt,
            streamContentType = contentType.takeIf { it.isNotBlank() },
            replayGain = replayGain,
        )
    }

    private fun SubAlbumRow.toItem(
        discography: Boolean = false,
        lastPlayed: String? = null,
        effectivePlayCount: Int = playCount,
    ): ShelfItem = ShelfItem(
        title = name,
        subtitle = if (discography) discographySubtitle() else releaseListSubtitle(),
        thumbnailUrl = cover(coverArt),
        videoId = null,
        browseId = id,
        releaseDate = releaseDate ?: year.takeIf { it > 0 }?.toString(),
        releaseType = primaryReleaseType(),
        addedAt = created,
        lastPlayed = lastPlayed,
        playCount = effectivePlayCount,
    )

    private data class AlbumStats(val lastPlayed: String?)

    private fun SQLiteDatabase.albumStats(generation: Long): Map<String, AlbumStats> {
        val sql = """SELECT albumId, MAX(played) AS lastPlayed
            FROM songs_effective WHERE generation=? AND albumId IS NOT NULL GROUP BY albumId"""
        return rawQuery(sql, arrayOf(generation.toString())).use { c ->
            val out = HashMap<String, AlbumStats>()
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val lastPlayed = if (c.isNull(1)) null else c.getString(1)?.takeIf { it.isNotBlank() }
                out[id] = AlbumStats(lastPlayed)
            }
            out
        }
    }


    private fun SubArtistRow.toItem(): ShelfItem = ShelfItem(
        title = name,
        subtitle = "Artist",
        thumbnailUrl = cover(coverArt),
        videoId = null,
        browseId = id,
    )

    private fun SubPlaylistRow.toItem(songs: Int = songCount): ShelfItem = ShelfItem(
        title = name,
        subtitle = if (songs > 0) "$songs songs" else owner.ifBlank { "Playlist" },
        thumbnailUrl = cover(coverArt),
        videoId = null,
        browseId = "VL$id",
    )

    private fun SubSongRow.toShelfTrack(): ShelfItem = ShelfItem(
        title = title,
        subtitle = artist,
        thumbnailUrl = cover(coverArt),
        videoId = id,
        browseId = null,
    )

    private fun SubAlbumRow.toBrowseItem(): BrowseItem = BrowseItem(
        browseId = id,
        title = name,
        subtitle = browseSubtitle(),
        thumbnailUrl = cover(coverArt),
        type = BrowseType.ALBUM,
    )

    private fun SubArtistRow.toBrowseItem(): BrowseItem = BrowseItem(
        browseId = id,
        title = name,
        subtitle = "Artist",
        thumbnailUrl = cover(coverArt),
        type = BrowseType.ARTIST,
    )

    private fun SubPlaylistRow.toBrowseItem(): BrowseItem = BrowseItem(
        browseId = "VL$id",
        title = name,
        subtitle = if (songCount > 0) "$songCount songs" else owner.ifBlank { "Playlist" },
        thumbnailUrl = cover(coverArt),
        type = BrowseType.PLAYLIST,
    )

    // ---- SQLite queries ------------------------------------------------------

    private fun SQLiteDatabase.querySongs(
        generation: Long,
        where: String? = null,
        args: Array<String> = emptyArray(),
        order: String = "artist COLLATE NOCASE, album COLLATE NOCASE, disc, track, title COLLATE NOCASE",
        limit: Int = -1,
        offset: Int = 0,
    ): List<SubSongRow> {
        val sql = buildString {
            append("SELECT * FROM songs_effective WHERE generation=?")
            if (!where.isNullOrBlank()) append(" AND ($where)")
            append(" ORDER BY ").append(order)
            if (limit > 0) append(" LIMIT ").append(limit).append(" OFFSET ").append(offset)
            else if (offset > 0) append(" LIMIT -1 OFFSET ").append(offset)
        }
        val allArgs = arrayOf(generation.toString()) + args
        return rawQuery(sql, allArgs).use { c ->
            val out = ArrayList<SubSongRow>(if (limit > 0) limit else 16)
            while (c.moveToNext()) out += c.toSongRow()
            out
        }
    }

    private fun SQLiteDatabase.queryAlbums(
        generation: Long,
        where: String? = null,
        args: Array<String> = emptyArray(),
        order: String = "name COLLATE NOCASE, artist COLLATE NOCASE",
        limit: Int = -1,
        offset: Int = 0,
    ): List<SubAlbumRow> {
        val sql = buildString {
            append("SELECT * FROM albums_effective WHERE generation=?")
            if (!where.isNullOrBlank()) append(" AND ($where)")
            append(" ORDER BY ").append(order)
            if (limit > 0) append(" LIMIT ").append(limit).append(" OFFSET ").append(offset)
            else if (offset > 0) append(" LIMIT -1 OFFSET ").append(offset)
        }
        return rawQuery(sql, arrayOf(generation.toString()) + args).use { c ->
            val out = ArrayList<SubAlbumRow>()
            while (c.moveToNext()) out += c.toAlbumRow()
            out
        }
    }

    private fun SQLiteDatabase.queryArtists(
        generation: Long,
        where: String? = null,
        args: Array<String> = emptyArray(),
        order: String = "sortName COLLATE NOCASE, name COLLATE NOCASE",
        limit: Int = -1,
        offset: Int = 0,
    ): List<SubArtistRow> {
        val sql = buildString {
            append("SELECT * FROM artists WHERE generation=?")
            if (!where.isNullOrBlank()) append(" AND ($where)")
            append(" ORDER BY ").append(order)
            if (limit > 0) append(" LIMIT ").append(limit).append(" OFFSET ").append(offset)
            else if (offset > 0) append(" LIMIT -1 OFFSET ").append(offset)
        }
        return rawQuery(sql, arrayOf(generation.toString()) + args).use { c ->
            val out = ArrayList<SubArtistRow>()
            while (c.moveToNext()) out += c.toArtistRow()
            out
        }
    }

    private fun SQLiteDatabase.queryPlaylists(
        generation: Long,
        where: String? = null,
        args: Array<String> = emptyArray(),
        order: String = "name COLLATE NOCASE",
        limit: Int = -1,
        offset: Int = 0,
    ): List<SubPlaylistRow> {
        val sql = buildString {
            append("SELECT * FROM playlists WHERE generation=?")
            if (!where.isNullOrBlank()) append(" AND ($where)")
            append(" ORDER BY ").append(order)
            if (limit > 0) append(" LIMIT ").append(limit).append(" OFFSET ").append(offset)
            else if (offset > 0) append(" LIMIT -1 OFFSET ").append(offset)
        }
        return rawQuery(sql, arrayOf(generation.toString()) + args).use { c ->
            val out = ArrayList<SubPlaylistRow>()
            while (c.moveToNext()) out += c.toPlaylistRow()
            out
        }
    }

    private fun SQLiteDatabase.queryPlaylistSongs(
        generation: Long,
        playlistId: String,
    ): List<Pair<Int, SubSongRow>> {
        val sql = """SELECT ps.position AS _entry_position, s.*
            FROM playlist_songs ps
            JOIN songs_effective s ON s.generation = ps.generation AND s.id = ps.songId
            WHERE ps.generation = ? AND ps.playlistId = ?
            ORDER BY ps.position"""
        return rawQuery(sql, arrayOf(generation.toString(), playlistId)).use { c ->
            val out = ArrayList<Pair<Int, SubSongRow>>()
            while (c.moveToNext()) {
                val pos = c.getInt(c.getColumnIndexOrThrow("_entry_position"))
                out += pos to c.toSongRow()
            }
            out
        }
    }

    private fun SQLiteDatabase.querySongById(generation: Long, id: String): SubSongRow? =
        querySongs(generation, "id=?", arrayOf(id), limit = 1).firstOrNull()

    private fun SQLiteDatabase.queryAlbumById(generation: Long, id: String): SubAlbumRow? =
        queryAlbums(generation, "id=?", arrayOf(id), limit = 1).firstOrNull()

    private fun SQLiteDatabase.queryArtistById(generation: Long, id: String): SubArtistRow? =
        queryArtists(generation, "id=?", arrayOf(id), limit = 1).firstOrNull()

    private fun SQLiteDatabase.queryPlaylistById(generation: Long, id: String): SubPlaylistRow? =
        queryPlaylists(generation, "id=?", arrayOf(id), limit = 1).firstOrNull()

    private fun SQLiteDatabase.queryGenres(generation: Long): List<String> {
        val sql = """SELECT DISTINCT genre FROM (
            SELECT genre FROM songs WHERE generation=? AND genre<>''
            UNION
            SELECT genre FROM albums WHERE generation=? AND genre<>''
        ) ORDER BY genre COLLATE NOCASE"""
        return rawQuery(sql, arrayOf(generation.toString(), generation.toString())).use { c ->
            val out = ArrayList<String>()
            while (c.moveToNext()) out += c.getString(0)
            out
        }
    }

    private fun SQLiteDatabase.firstPlaylistCover(playlistId: String): String? {
        val gen = database.activeGeneration()
        val row = rawQuery(
            """SELECT s.coverArt FROM playlist_songs ps
                JOIN songs s ON s.generation=ps.generation AND s.id=ps.songId
                WHERE ps.generation=? AND ps.playlistId=? AND s.coverArt IS NOT NULL
                ORDER BY ps.position LIMIT 1""",
            arrayOf(gen.toString(), playlistId),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
        return cover(row)
    }

    private fun genreCount(db: SQLiteDatabase, generation: Long, genre: String): Int =
        db.rawQuery(
            "SELECT COUNT(*) FROM songs WHERE generation=? AND genre=?",
            arrayOf(generation.toString(), genre),
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    private fun allSongCount(db: SQLiteDatabase, generation: Long): Int =
        db.rawQuery("SELECT COUNT(*) FROM songs WHERE generation=?", arrayOf(generation.toString()))
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    private fun firstCover(
        db: SQLiteDatabase,
        table: String,
        generation: Long,
        where: String = "",
        args: Array<String> = emptyArray(),
    ): String? {
        val sql = if (where.isBlank()) {
            "SELECT coverArt FROM $table WHERE generation=? AND coverArt IS NOT NULL LIMIT 1"
        } else {
            "SELECT coverArt FROM $table WHERE generation=? AND $where AND coverArt IS NOT NULL LIMIT 1"
        }
        return db.rawQuery(sql, arrayOf(generation.toString()) + args).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun likeArg(term: String): String =
        "%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    private fun prefixArg(term: String): String =
        term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    private fun offlineMode(): Boolean = AppSettings.offlineMode.value

    private fun savedSongIds(): Set<String> = Downloads.saved.value.keys

    private fun savedAlbumIds(): Set<String> {
        val saved = savedSongIds()
        if (saved.isEmpty()) return emptySet()
        return Downloads.collections.value.values
            .filter { record ->
                val id = record.id
                !id.startsWith("VL") && !id.startsWith("PL") &&
                    !id.startsWith("pl-") && !id.startsWith("local:playlist:") &&
                    record.videoIds.any { it in saved }
            }
            .map { it.id }
            .toSet()
    }

    private fun SQLiteDatabase.querySongsByIds(
        generation: Long,
        ids: Set<String>,
        order: String = "artist COLLATE NOCASE, album COLLATE NOCASE, disc, track, title COLLATE NOCASE",
        limit: Int = -1,
    ): List<SubSongRow> {
        if (ids.isEmpty()) return emptyList()
        if (ids.size <= 800) {
            val placeholders = ids.joinToString(",") { "?" }
            val sql = "SELECT * FROM songs_effective WHERE generation=? AND id IN ($placeholders) ORDER BY $order" +
                if (limit > 0) " LIMIT $limit" else ""
            return rawQuery(sql, arrayOf(generation.toString()) + ids.toTypedArray()).use { c ->
                val out = ArrayList<SubSongRow>()
                while (c.moveToNext()) out += c.toSongRow()
                out
            }
        }
        val rows = querySongs(generation, order = order).filter { it.id in ids }
        return if (limit > 0) rows.take(limit) else rows
    }

    private fun SQLiteDatabase.downloadedShelves(gen: Long, genre: String? = null): List<HomeShelf> {
        val savedSongs = savedSongIds()
        val savedAlbums = savedAlbumIds()
        val albums = albumReleaseOrder(
            queryAlbums(gen).filter { album ->
                album.id in savedAlbums && (genre == null || album.genre.equals(genre, ignoreCase = true))
            },
        )
        val songs = querySongsByIds(
            gen,
            savedSongs,
            order = "COALESCE(NULLIF(played,''),'') DESC, title COLLATE NOCASE",
        ).filter { genre == null || it.genre.equals(genre, ignoreCase = true) }
        return buildList {
            if (albums.isNotEmpty()) {
                add(HomeShelf("Downloaded albums", albums.map { it.toItem() }))
            }
            if (songs.isNotEmpty()) {
                add(
                    HomeShelf(
                        "Downloaded songs",
                        songs.map { it.toShelfTrack() },
                        layout = ShelfLayout.LIST,
                    ),
                )
            }
        }
    }

    private fun List<Song>.offlineFilter(): List<Song> {
        if (!offlineMode()) return this
        val saved = savedSongIds()
        return filter { it.videoId in saved }
    }

    // ---- Continuation tokens -------------------------------------------------

    private fun makeToken(kind: String, offset: Int, arg: String = ""): String {
        val raw = "$kind|$offset|$arg"
        return "s1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(Charsets.UTF_8))
    }

    private data class Token(val kind: String, val offset: Int, val arg: String)

    private fun parseToken(token: String): Token? {
        if (!token.startsWith("s1:")) return null
        return runCatching {
            val raw = String(Base64.getUrlDecoder().decode(token.removePrefix("s1:")), Charsets.UTF_8)
            val parts = raw.split("|", limit = 3)
            if (parts.size < 2) return null
            Token(parts[0], parts[1].toIntOrNull() ?: 0, parts.getOrElse(2) { "" })
        }.getOrNull()
    }

    private fun entryToken(position: Int, songId: String): String = "$position:$songId"

    private fun parseEntryToken(token: String): Pair<Int, String>? {
        val idx = token.indexOf(':')
        if (idx <= 0) return null
        val pos = token.substring(0, idx).toIntOrNull() ?: return null
        return pos to token.substring(idx + 1)
    }

    private fun stripVl(browseId: String): String = browseId.removePrefix("VL")

    private fun String?.realLabel(): String? {
        val value = this?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.equals("[no label]", ignoreCase = true) || value.equals("no label", ignoreCase = true)) return null
        return value
    }

    private fun SubAlbumRow.isSingleOrEp(): Boolean =
        releaseTypes.split(',').any { it.trim().lowercase() in setOf("single", "ep") }

    private fun SubAlbumRow.primaryReleaseType(): String {
        val types = releaseTypes.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        return listOf(
            "single", "ep", "album", "compilation", "soundtrack", "live",
            "remix", "mixtape/street", "dj-mix", "other",
        ).firstOrNull { it in types } ?: types.firstOrNull() ?: "album"
    }

    // ---- Home ----------------------------------------------------------------

    override suspend fun home(chipParams: String?): Result<HomeFeed> = guard {
        if (offlineMode()) {
            val shelves = read { db, gen -> db.downloadedShelves(gen).map { shelf ->
                if (shelf.layout == ShelfLayout.LIST) {
                    shelf.copy(items = shelf.items.take(20))
                } else {
                    shelf.copy(items = shelf.items.take(20))
                }
            } }
            return@guard HomeFeed(shelves = shelves, continuation = null)
        }
        val shelves = read { db, gen ->
            buildList {
                val recentAlbums = db.queryAlbums(
                    gen,
                    order = "COALESCE(NULLIF(created,''),'') DESC, name COLLATE NOCASE DESC",
                    limit = 12,
                )
                if (recentAlbums.isNotEmpty()) {
                    add(HomeShelf("Recently added", recentAlbums.map({ it.toItem() })))
                }
                val favorites = db.querySongs(
                    gen,
                    where = "starred=1",
                    order = "COALESCE(NULLIF(played,''),'') DESC, artist COLLATE NOCASE, title COLLATE NOCASE",
                    limit = 12,
                )
                if (favorites.isNotEmpty()) {
                    add(HomeShelf("Favorites", favorites.map({ it.toShelfTrack() }), layout = ShelfLayout.LIST))
                }
                val playlists = db.queryPlaylists(gen, limit = 12)
                if (playlists.isNotEmpty()) {
                    add(HomeShelf(YtMusicRepository.PLAYLISTS_SHELF, playlists.map({ it.toItem() })))
                }
                val randomAlbums = db.queryAlbums(gen, order = "RANDOM()", limit = 12)
                if (randomAlbums.isNotEmpty()) {
                    add(HomeShelf("Random albums", randomAlbums.map({ it.toItem() })))
                }
                val randomSongs = db.querySongs(gen, order = "RANDOM()", limit = 12)
                if (randomSongs.isNotEmpty()) {
                    add(HomeShelf("Random picks", randomSongs.map({ it.toShelfTrack() }), layout = ShelfLayout.LIST))
                }
            }
        }
        HomeFeed(shelves = shelves, continuation = null)
    }

    override suspend fun homeRecentlyPlayed(): Result<HomeShelf?> = guard {
        val songs = read { db, gen ->
            val rows = db.querySongs(
                gen,
                where = "played IS NOT NULL AND played<>''",
                order = "played DESC, id",
                limit = 20,
            )
            if (offlineMode()) rows.filter { it.id in savedSongIds() } else rows
        }
        if (songs.isEmpty()) null else HomeShelf(
            title = "Recently played",
            items = songs.map({ it.toShelfTrack() }),
            layout = ShelfLayout.LIST,
        )
    }

    override suspend fun homeSupplement(browseId: String): Result<List<HomeShelf>> =
        Result.success(emptyList())

    override suspend fun moreHome(token: String): Result<HomeFeed> =
        Result.success(HomeFeed(emptyList(), null))

    // ---- History / recents ---------------------------------------------------

    private fun playedSongs(db: SQLiteDatabase, gen: Long, limit: Int = -1): List<SubSongRow> =
        db.querySongs(
            gen,
            where = "played IS NOT NULL AND played<>''",
            order = "played DESC, id",
            limit = limit,
        )

    private fun SubSongRow.toHistorySong(): Song = toSong().copy(feedbackToken = id)

    override suspend fun history(): Result<List<Song>> = guard {
        read { db, gen ->
            val rows = playedSongs(db, gen)
            val visible = if (offlineMode()) rows.filter { it.id in savedSongIds() } else rows
            visible.map { it.toHistorySong() }
        }
    }

    override suspend fun recents(): Result<List<Song>> = guard {
        read { db, gen ->
            val rows = playedSongs(db, gen, limit = 50)
            val visible = if (offlineMode()) rows.filter { it.id in savedSongIds() } else rows
            visible.map { it.toHistorySong() }
        }
    }

    override suspend fun removeFromHistory(token: String): Result<Unit> = guard {
        write { db, _ ->
            db.execSQL("UPDATE songs SET played=NULL WHERE id=?", arrayOf(token))
        }
    }

    override suspend fun recentHistory(): Result<List<Song>> = history()

    override suspend fun quickPicks(
        excludeSongIds: Set<String>,
        shelves: List<HomeShelf>?,
    ): Result<List<Song>> = guard {
        if (offlineMode()) {
            val saved = savedSongIds()
            val songs = read { db, gen ->
                db.querySongsByIds(gen, saved, order = "RANDOM()", limit = 20 + excludeSongIds.size)
                    .filterNot { it.id in excludeSongIds }
                    .map { it.toSong() }
                    .take(20)
            }
            return@guard songs
        }
        val songs = read { db, gen ->
            val candidateLimit = (excludeSongIds.size + 40).coerceAtMost(300)
            val random = db.querySongs(gen, order = "RANDOM()", limit = candidateLimit)
            val filtered = random.filterNot { it.id in excludeSongIds }
            val base = if (filtered.size >= 20) filtered else {
                val extra = db.querySongs(gen, order = "RANDOM()", limit = 120)
                    .filterNot { it.id in excludeSongIds }
                    .distinctBy { it.id }
                filtered + extra.filterNot { s -> filtered.any { it.id == s.id } }
            }
            base.take(20).map { it.toSong() }
        }
        songs
    }

    // ---- Explore -------------------------------------------------------------

    override suspend fun moodAndGenres(): Result<List<MoodGenreSection>> = guard {
        if (offlineMode()) {
            val (hasDownloads, genres) = read { db, gen ->
                val saved = savedSongIds()
                val has = saved.isNotEmpty() || savedAlbumIds().isNotEmpty()
                val list = db.querySongsByIds(gen, saved)
                    .map { it.genre }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .sortedBy { it.lowercase() }
                has to list
            }
            if (!hasDownloads) return@guard emptyList()
            return@guard buildList {
                add(
                    MoodGenreSection(
                        title = "Downloaded",
                        items = listOf(
                            MoodGenre("Downloaded albums", "subsonic:recent", null),
                            MoodGenre("Downloaded songs", "subsonic:random", null),
                        ),
                    ),
                )
                if (genres.isNotEmpty()) {
                    add(MoodGenreSection("Genres", genres.map { MoodGenre(it, "genre:$it", null) }))
                }
            }
        }
        val (genres, hasSongs) = read { db, gen -> db.queryGenres(gen) to (allSongCount(db, gen) > 0) }
        buildList {
            if (hasSongs) {
                add(
                    MoodGenreSection(
                        title = "Discover",
                        items = listOf(
                            MoodGenre("Random songs", "subsonic:random", null),
                            MoodGenre("Recently added", "subsonic:recent", null),
                        ),
                    ),
                )
            }
            if (genres.isNotEmpty()) {
                add(
                    MoodGenreSection(
                        title = "Genres",
                        items = genres.map { MoodGenre(it, "genre:$it", null) },
                    ),
                )
            }
        }
    }

    override suspend fun moodGenreShelves(browseId: String, params: String?): Result<List<HomeShelf>> = guard {
        if (offlineMode()) {
            val shelves = read { db, gen ->
                when {
                    browseId == "subsonic:random" || browseId == "subsonic:recent" ->
                        db.downloadedShelves(gen)
                    browseId.startsWith("genre:") ->
                        db.downloadedShelves(gen, browseId.removePrefix("genre:"))
                    else -> emptyList()
                }
            }
            return@guard shelves
        }
        read { db, gen ->
            when {
                browseId == "subsonic:random" -> listOfNotNull(
                    db.queryAlbums(gen, order = "RANDOM()", limit = 12)
                        .takeIf { it.isNotEmpty() }
                        ?.let { HomeShelf("Random albums", it.map({ it.toItem() })) },
                    db.querySongs(gen, order = "RANDOM()", limit = 20)
                        .takeIf { it.isNotEmpty() }
                        ?.let { HomeShelf("Random songs", it.map({ it.toShelfTrack() }), layout = ShelfLayout.LIST) },
                )
                browseId == "subsonic:recent" -> listOfNotNull(
                    db.queryAlbums(
                        gen,
                        order = "COALESCE(NULLIF(created,''),'') DESC, name COLLATE NOCASE DESC",
                        limit = 20,
                    ).takeIf { it.isNotEmpty() }
                        ?.let { HomeShelf("Recently added", it.map({ it.toItem() })) },
                    playedSongs(db, gen, limit = 20)
                        .takeIf { it.isNotEmpty() }
                        ?.let { HomeShelf("Recently played", it.map({ it.toShelfTrack() }), layout = ShelfLayout.LIST) },
                )
                browseId.startsWith("genre:") -> {
                    val genre = browseId.removePrefix("genre:")
                    val albums = albumReleaseOrder(
                        db.queryAlbums(
                            gen,
                            where = "genre=?",
                            args = arrayOf(genre),
                        ),
                    ).take(20)
                    val artistsSql = """SELECT DISTINCT ar.* FROM artists ar
                        WHERE ar.generation=? AND ar.id IN (
                            SELECT artistId FROM songs WHERE generation=? AND genre=? AND artistId IS NOT NULL
                            UNION
                            SELECT artistId FROM albums WHERE generation=? AND genre=? AND artistId IS NOT NULL
                        ) ORDER BY ar.sortName COLLATE NOCASE, ar.name COLLATE NOCASE LIMIT 20"""
                    val artists = db.rawQuery(
                        artistsSql,
                        arrayOf(gen.toString(), gen.toString(), genre, gen.toString(), genre),
                    ).use { c ->
                        val out = ArrayList<SubArtistRow>()
                        while (c.moveToNext()) out += c.toArtistRow()
                        out
                    }
                    val songs = db.querySongs(
                        gen,
                        where = "genre=?",
                        args = arrayOf(genre),
                        order = "COALESCE(playCount,0) DESC, RANDOM()",
                        limit = 20,
                    )
                    listOfNotNull(
                        albums.takeIf { it.isNotEmpty() }
                            ?.let { HomeShelf("Albums", it.map({ it.toItem() })) },
                        artists.takeIf { it.isNotEmpty() }
                            ?.let { HomeShelf("Artists", it.map({ it.toItem() })) },
                        songs.takeIf { it.isNotEmpty() }
                            ?.let { HomeShelf("Songs", it.map({ it.toShelfTrack() }), layout = ShelfLayout.LIST) },
                    )
                }
                else -> emptyList()
            }
        }
    }

    override suspend fun moodGenreArtwork(browseId: String, params: String?): Result<String?> = guard {
        if (offlineMode()) {
            val genre = if (browseId.startsWith("genre:")) browseId.removePrefix("genre:") else null
            return@guard read { db, gen ->
                db.downloadedShelves(gen, genre)
                    .asSequence()
                    .flatMap { it.items.asSequence() }
                    .mapNotNull { it.thumbnailUrl?.takeIf { url -> !url.startsWith("http") } ?: it.thumbnailUrl }
                    .firstOrNull()
            }
        }
        read { db, gen ->
            when {
                browseId.startsWith("genre:") -> {
                    val genre = browseId.removePrefix("genre:")
                    cover(
                        firstCover(db, "albums", gen, "genre=?", arrayOf(genre))
                            ?: firstCover(db, "songs", gen, "genre=?", arrayOf(genre)),
                    )
                }
                browseId == "subsonic:random" ->
                    cover(firstCover(db, "albums", gen))
                        ?: cover(firstCover(db, "songs", gen))
                browseId == "subsonic:recent" ->
                    cover(
                        db.queryAlbums(
                            gen,
                            order = "COALESCE(NULLIF(created,''),'') DESC, name COLLATE NOCASE",
                            limit = 1,
                        ).firstOrNull()?.coverArt,
                    ) ?: cover(firstCover(db, "songs", gen))
                else -> null
            }
        }
    }

    // ---- Search --------------------------------------------------------------

    private fun count(c: Cursor): Int = if (c.moveToFirst()) c.getInt(0) else 0

    private fun searchTracks(
        db: SQLiteDatabase,
        gen: Long,
        query: String,
        limit: Int,
        offset: Int,
        starredOnly: Boolean = false,
    ): List<SubSongRow> {
        val like = likeArg(query)
        val starClause = if (starredOnly) " AND starred=1" else ""
        val sql = """SELECT * FROM songs_effective WHERE generation=?$starClause AND (
            title LIKE ? ESCAPE '\' OR artist LIKE ? ESCAPE '\' OR album LIKE ? ESCAPE '\'
        ) ORDER BY
            CASE WHEN title LIKE ? ESCAPE '\' THEN 0 WHEN artist LIKE ? ESCAPE '\' THEN 1 ELSE 2 END,
            title COLLATE NOCASE, artist COLLATE NOCASE
            LIMIT ? OFFSET ?"""
        return db.rawQuery(
            sql,
            arrayOf(gen.toString(), like, like, like, prefixArg(query), prefixArg(query), limit.toString(), offset.toString()),
        ).use { c ->
            val out = ArrayList<SubSongRow>(limit)
            while (c.moveToNext()) out += c.toSongRow()
            out
        }
    }

    private fun searchAlbums(db: SQLiteDatabase, gen: Long, query: String, limit: Int, offset: Int): List<SubAlbumRow> {
        val like = likeArg(query)
        val sql = """SELECT * FROM albums_effective WHERE generation=? AND (
            name LIKE ? ESCAPE '\' OR artist LIKE ? ESCAPE '\'
        ) ORDER BY CASE WHEN name LIKE ? ESCAPE '\' THEN 0 ELSE 1 END,
            name COLLATE NOCASE, artist COLLATE NOCASE LIMIT ? OFFSET ?"""
        return db.rawQuery(
            sql,
            arrayOf(gen.toString(), like, like, prefixArg(query), limit.toString(), offset.toString()),
        ).use { c ->
            val out = ArrayList<SubAlbumRow>(limit)
            while (c.moveToNext()) out += c.toAlbumRow()
            out
        }
    }

    private fun searchArtists(db: SQLiteDatabase, gen: Long, query: String, limit: Int, offset: Int): List<SubArtistRow> {
        val like = likeArg(query)
        val sql = """SELECT * FROM artists WHERE generation=? AND (
            name LIKE ? ESCAPE '\' OR sortName LIKE ? ESCAPE '\'
        ) ORDER BY CASE WHEN name LIKE ? ESCAPE '\' THEN 0 ELSE 1 END,
            sortName COLLATE NOCASE, name COLLATE NOCASE LIMIT ? OFFSET ?"""
        return db.rawQuery(
            sql,
            arrayOf(gen.toString(), like, like, prefixArg(query), limit.toString(), offset.toString()),
        ).use { c ->
            val out = ArrayList<SubArtistRow>(limit)
            while (c.moveToNext()) out += c.toArtistRow()
            out
        }
    }

    private fun searchPlaylists(db: SQLiteDatabase, gen: Long, query: String, limit: Int, offset: Int): List<SubPlaylistRow> {
        val like = likeArg(query)
        val sql = """SELECT * FROM playlists WHERE generation=? AND name LIKE ? ESCAPE '\'
            ORDER BY name COLLATE NOCASE LIMIT ? OFFSET ?"""
        return db.rawQuery(
            sql,
            arrayOf(gen.toString(), like, limit.toString(), offset.toString()),
        ).use { c ->
            val out = ArrayList<SubPlaylistRow>(limit)
            while (c.moveToNext()) out += c.toPlaylistRow()
            out
        }
    }

    private fun buildSearchPage(query: String, filter: SearchFilter, page: Int): YtMusicRepository.SearchPage {
        val term = query.trim()
        if (term.isEmpty()) return YtMusicRepository.SearchPage(emptyList(), null)
        if (offlineMode()) return buildOfflineSearchPage(term, filter, page)
        return database.read { db, gen ->
            val rows = ArrayList<SearchResult>()
            var hasMore = false
            when (filter) {
                SearchFilter.ALL -> {
                    val trackLimit = 12
                    val albumLimit = 6
                    val artistLimit = 6
                    val playlistLimit = 6
                    val trackOffset = page * trackLimit
                    val albumOffset = page * albumLimit
                    val artistOffset = page * artistLimit
                    val playlistOffset = page * playlistLimit
                    val tracks = searchTracks(db, gen, term, trackLimit + 1, trackOffset)
                    if (tracks.size > trackLimit) hasMore = true
                    tracks.take(trackLimit).forEach { rows += SearchResult.Track(it.toSong()) }
                    val albums = searchAlbums(db, gen, term, albumLimit + 1, albumOffset)
                    if (albums.size > albumLimit) hasMore = true
                    albums.take(albumLimit).forEach { rows += SearchResult.Browse(it.toBrowseItem()) }
                    val artists = searchArtists(db, gen, term, artistLimit + 1, artistOffset)
                    if (artists.size > artistLimit) hasMore = true
                    artists.take(artistLimit).forEach { rows += SearchResult.Browse(it.toBrowseItem()) }
                    val playlists = searchPlaylists(db, gen, term, playlistLimit + 1, playlistOffset)
                    if (playlists.size > playlistLimit) hasMore = true
                    playlists.take(playlistLimit).forEach { rows += SearchResult.Browse(it.toBrowseItem()) }
                }
                SearchFilter.SONGS, SearchFilter.LIBRARY, SearchFilter.VIDEOS -> {
                    val limit = 40
                    val offset = page * limit
                    if (filter != SearchFilter.VIDEOS) {
                        val tracks = searchTracks(
                            db, gen, term, limit + 1, offset,
                            starredOnly = filter == SearchFilter.LIBRARY,
                        )
                        if (tracks.size > limit) hasMore = true
                        tracks.take(limit).forEach { rows += SearchResult.Track(it.toSong()) }
                    }
                }
                SearchFilter.ALBUMS -> {
                    val limit = 40
                    val got = searchAlbums(db, gen, term, limit + 1, page * limit)
                    if (got.size > limit) hasMore = true
                    got.take(limit).forEach { rows += SearchResult.Browse(it.toBrowseItem()) }
                }
                SearchFilter.ARTISTS -> {
                    val limit = 40
                    val got = searchArtists(db, gen, term, limit + 1, page * limit)
                    if (got.size > limit) hasMore = true
                    got.take(limit).forEach { rows += SearchResult.Browse(it.toBrowseItem()) }
                }
                SearchFilter.PLAYLISTS -> {
                    val limit = 40
                    val got = searchPlaylists(db, gen, term, limit + 1, page * limit)
                    if (got.size > limit) hasMore = true
                    got.take(limit).forEach { rows += SearchResult.Browse(it.toBrowseItem()) }
                }
            }
            YtMusicRepository.SearchPage(
                rows = rows,
                continuation = if (hasMore) makeToken("search", page + 1, "${filter.name}|$term") else null,
            )
        }
    }

    private fun buildOfflineSearchPage(
        term: String,
        filter: SearchFilter,
        page: Int,
    ): YtMusicRepository.SearchPage {
        val savedSongs = savedSongIds()
        val savedAlbums = savedAlbumIds()
        return database.read { db, gen ->
            val rows = ArrayList<SearchResult>()
            var hasMore = false
            val savedTracks = searchTracks(db, gen, term, 1000, 0)
                .filter { it.id in savedSongs }
            val savedAlbumRows = searchAlbums(db, gen, term, 1000, 0)
                .filter { it.id in savedAlbums }
            when (filter) {
                SearchFilter.ALL -> {
                    val trackLimit = 12
                    val albumLimit = 6
                    val trackOffset = page * trackLimit
                    val albumOffset = page * albumLimit
                    savedTracks.drop(trackOffset).take(trackLimit).forEach {
                        rows += SearchResult.Track(it.toSong())
                    }
                    if (savedTracks.size > trackOffset + trackLimit) hasMore = true
                    savedAlbumRows.drop(albumOffset).take(albumLimit).forEach {
                        rows += SearchResult.Browse(it.toBrowseItem())
                    }
                    if (savedAlbumRows.size > albumOffset + albumLimit) hasMore = true
                }
                SearchFilter.SONGS, SearchFilter.LIBRARY -> {
                    val limit = 40
                    val offset = page * limit
                    val filtered = if (filter == SearchFilter.LIBRARY) {
                        savedTracks.filter { it.starred }
                    } else savedTracks
                    filtered.drop(offset).take(limit).forEach { rows += SearchResult.Track(it.toSong()) }
                    if (filtered.size > offset + limit) hasMore = true
                }
                SearchFilter.ALBUMS -> {
                    val limit = 40
                    val offset = page * limit
                    savedAlbumRows.drop(offset).take(limit).forEach {
                        rows += SearchResult.Browse(it.toBrowseItem())
                    }
                    if (savedAlbumRows.size > offset + limit) hasMore = true
                }
                SearchFilter.ARTISTS, SearchFilter.PLAYLISTS, SearchFilter.VIDEOS -> Unit
            }
            YtMusicRepository.SearchPage(
                rows = rows,
                continuation = if (hasMore) makeToken("search", page + 1, "${filter.name}|$term") else null,
            )
        }
    }

    override suspend fun searchPage(
        query: String,
        filter: SearchFilter,
        anonymous: Boolean,
    ): Result<YtMusicRepository.SearchPage> = guard {
        withContext(Dispatchers.IO) { buildSearchPage(query, filter, 0) }
    }

    override suspend fun searchContinuation(
        token: String,
        filter: SearchFilter,
    ): Result<YtMusicRepository.SearchPage> = guard {
        val decoded = parseToken(token) ?: throw IllegalArgumentException("Invalid search token")
        val parts = decoded.arg.split("|", limit = 2)
        val tokenFilter = parts.getOrNull(0)?.let { runCatching { SearchFilter.valueOf(it) }.getOrNull() } ?: filter
        val query = parts.getOrNull(1).orEmpty()
        withContext(Dispatchers.IO) { buildSearchPage(query, tokenFilter, decoded.offset) }
    }

    override suspend fun search(query: String, filter: SearchFilter): Result<List<SearchResult>> =
        searchPage(query, filter, true).map { it.rows }

    override suspend fun searchSuggestions(input: String): Result<List<String>> = guard {
        val term = input.trim()
        if (term.isEmpty()) return@guard emptyList()
        if (offlineMode()) {
            val songs = read { db, gen -> db.querySongsByIds(gen, savedSongIds()) }
            val needle = term.lowercase()
            val out = LinkedHashSet<String>()
            songs.forEach { row ->
                listOf(row.title, row.artist, row.album).forEach { value ->
                    if (value.isNotBlank() && value.lowercase().startsWith(needle)) out += value
                }
            }
            return@guard out.take(10).toList()
        }
        val prefix = prefixArg(term)
        read { db, gen ->
            val out = LinkedHashSet<String>()
            fun collect(sql: String, args: Array<String>) {
                db.rawQuery(sql, args).use { c ->
                    while (c.moveToNext()) {
                        val value = c.getString(0)
                        if (value.isNotBlank()) out += value
                    }
                }
            }
            collect(
                "SELECT DISTINCT title FROM songs WHERE generation=? AND title LIKE ? ESCAPE '\\' ORDER BY title COLLATE NOCASE LIMIT 6",
                arrayOf(gen.toString(), prefix),
            )
            collect(
                "SELECT DISTINCT name FROM artists WHERE generation=? AND name LIKE ? ESCAPE '\\' ORDER BY name COLLATE NOCASE LIMIT 4",
                arrayOf(gen.toString(), prefix),
            )
            collect(
                "SELECT DISTINCT name FROM albums WHERE generation=? AND name LIKE ? ESCAPE '\\' ORDER BY name COLLATE NOCASE LIMIT 4",
                arrayOf(gen.toString(), prefix),
            )
            out.take(10).toList()
        }
    }

    override suspend fun searchTypeahead(input: String): Result<YtMusicRepository.SearchPage> =
        searchPage(input, SearchFilter.ALL, true)

    // ---- Account / library ---------------------------------------------------

    override suspend fun songInfo(songId: String): Result<SongInfo?> = guard {
        read { db, gen ->
            val song = db.querySongById(gen, songId) ?: return@read null
            val album = song.albumId?.let { db.queryAlbumById(gen, it) }
            SongInfo(
                album = song.album.takeIf { it.isNotBlank() },
                releaseDate = album?.releaseDate,
                releaseYear = album?.year?.takeIf { it > 0 }?.toString(),
                views = song.playCount.toString(),
                likes = if (song.starred) "★" else "—",
                comments = song.comment.takeIf { it.isNotBlank() },
            )
        }
    }

    override suspend fun songSize(songId: String): Long? = guard {
        read { db, gen ->
            db.querySongById(gen, songId)?.size?.takeIf { it > 0 }
        }
    }.getOrNull()

    override suspend fun songDuration(songId: String): Int? = guard {
        read { db, gen ->
            if (gen <= 0L) return@read null
            db.rawQuery(
                "SELECT duration FROM songs WHERE generation=? AND id=? LIMIT 1",
                arrayOf(gen.toString(), songId),
            ).use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    cursor.getInt(0).takeIf { it > 0 }
                } else {
                    null
                }
            }
        }
    }.getOrNull()


    override suspend fun account(): Result<Account> = Result.success(
        Account(
            name = SubsonicConfig.username.ifBlank { "Subsonic" },
            email = SubsonicConfig.baseUrl,
            thumbnailUrl = null,
        ),
    )

    override suspend fun accountChannels(): Result<List<AccountChannel>> = Result.success(emptyList())

    private fun SubSongRow.toLikedItem(): ShelfItem = ShelfItem(
        title = "Liked Music",
        subtitle = "Playlist",
        thumbnailUrl = cover(coverArt),
        videoId = null,
        browseId = YtMusicRepository.LIKED_MUSIC,
    )

    private fun likedShelfItem(db: SQLiteDatabase, gen: Long, count: Int, cover: String?): ShelfItem = ShelfItem(
        title = "Liked Music",
        subtitle = "$count songs",
        thumbnailUrl = cover ?: firstCover(db, "songs", gen, "starred=1")?.let { this.cover(it) },
        videoId = null,
        browseId = YtMusicRepository.LIKED_MUSIC,
    )

    override suspend fun library(): Result<LibraryPage> = guard {
        if (offlineMode()) {
            return@guard read { db, gen ->
                val saved = savedSongIds()
                val songs = db.querySongsByIds(gen, saved)
                val liked = songs.filter { it.starred }
                LikeState.seedLiked(liked.mapTo(HashSet()) { it.id })
                val albumStats = db.albumStats(gen)
                val albums = db.queryAlbums(gen).filter { it.id in savedAlbumIds() }
                val shelves = buildList {
                    if (albums.isNotEmpty()) {
                        add(
                            HomeShelf(
                                "Albums",
                                albums.map { album ->
                                    album.toItem(lastPlayed = albumStats[album.id]?.lastPlayed)
                                },
                            ),
                        )
                    }
                    if (songs.isNotEmpty()) {
                        add(
                            HomeShelf(
                                "Tracks",
                                listOf(
                                    ShelfItem(
                                        title = "Downloaded songs",
                                        subtitle = "${songs.size} songs",
                                        thumbnailUrl = songs.firstOrNull()?.let { cover(it.coverArt) },
                                        videoId = null,
                                        browseId = "offline:songs",
                                    ),
                                ),
                            ),
                        )
                    }
                }
                LibraryPage(
                    likedSongs = liked.map { it.toSong() },
                    librarySongs = emptyList(),
                    shelves = shelves,
                )
            }
        }
        read { db, gen ->
            val liked = db.querySongs(
                gen,
                where = "starred=1",
                order = "artist COLLATE NOCASE, album COLLATE NOCASE, disc, track, title COLLATE NOCASE",
            )
            LikeState.seedLiked(liked.mapTo(HashSet()) { it.id })
            val playlistRows = db.queryPlaylists(gen)
            val playlistsShelf = HomeShelf(
                title = YtMusicRepository.PLAYLISTS_SHELF,
                items = listOf(likedShelfItem(db, gen, liked.size, liked.firstOrNull()?.coverArt)) +
                    playlistRows.map { it.toItem() },
            )
            val albumStats = db.albumStats(gen)
            val albums = db.queryAlbums(gen)
            val artists = db.queryArtists(gen)
            val genres = db.queryGenres(gen)
            val songCount = allSongCount(db, gen)
            val shelves = buildList {
                add(playlistsShelf)
                if (albums.isNotEmpty()) {
                    add(
                        HomeShelf(
                            "Albums",
                            albums.map { album ->
                                album.toItem(lastPlayed = albumStats[album.id]?.lastPlayed)
                            },
                        ),
                    )
                }
                if (artists.isNotEmpty()) add(HomeShelf("Artists", artists.map({ it.toItem() })))
                if (genres.isNotEmpty()) {
                    add(
                        HomeShelf(
                            "Genres",
                            genres.map { genre ->
                                ShelfItem(
                                    title = genre,
                                    subtitle = "Genre",
                                    thumbnailUrl = cover(
                                        firstCover(db, "albums", gen, "genre=?", arrayOf(genre))
                                            ?: firstCover(db, "songs", gen, "genre=?", arrayOf(genre)),
                                    ),
                                    videoId = null,
                                    browseId = "genre:$genre",
                                )
                            },
                        ),
                    )
                }
                if (songCount > 0) {
                    add(
                        HomeShelf(
                            "Tracks",
                            listOf(
                                ShelfItem(
                                    title = "All tracks",
                                    subtitle = "$songCount songs",
                                    thumbnailUrl = firstCover(db, "songs", gen)?.let { cover(it) },
                                    videoId = null,
                                    browseId = "subsonic:tracks",
                                ),
                            ),
                        ),
                    )
                }
            }
            LibraryPage(
                likedSongs = liked.map { it.toSong() },
                librarySongs = emptyList(),
                shelves = shelves,
            )
        }
    }

    override suspend fun downloadedCollectionInfo(
        ids: List<String>,
    ): Result<Map<String, DownloadedCollectionInfo>> = guard {
        if (ids.isEmpty()) return@guard emptyMap()
        read { db, gen ->
            buildMap {
                ids.distinct().forEach { id ->
                    val album = db.queryAlbumById(gen, id)
                    if (album != null) {
                        put(
                            id,
                            DownloadedCollectionInfo(
                                id = id,
                                title = album.name,
                                subtitle = album.releaseListSubtitle(),
                                headerSubtitle = album.detailHeaderSubtitle(),
                                thumbnailUrl = cover(album.coverArt),
                                playlist = false,
                            ),
                        )
                        return@forEach
                    }
                    if (id == YtMusicRepository.LIKED_MUSIC) {
                        val count = count(
                            db.rawQuery(
                                "SELECT COUNT(*) FROM songs WHERE generation=? AND starred=1",
                                arrayOf(gen.toString()),
                            ),
                        )
                        put(
                            id,
                            DownloadedCollectionInfo(
                                id = id,
                                title = text(R.string.auto_liked),
                                subtitle = "$count songs",
                                headerSubtitle = "$count songs",
                                thumbnailUrl = cover(firstCover(db, "songs", gen, "starred=1")),
                                playlist = true,
                            ),
                        )
                        return@forEach
                    }
                    val playlist = db.queryPlaylistById(gen, stripVl(id))
                    if (playlist != null) {
                        val count = playlist.songCount
                        put(
                            id,
                            DownloadedCollectionInfo(
                                id = id,
                                title = playlist.name,
                                subtitle = if (count > 0) "$count songs" else playlist.owner.ifBlank { "Playlist" },
                                headerSubtitle = playlist.owner.ifBlank {
                                    if (count > 0) "$count songs" else "Playlist"
                                },
                                thumbnailUrl = cover(playlist.coverArt) ?: db.firstPlaylistCover(playlist.id),
                                playlist = true,
                            ),
                        )
                    }
                }
            }
        }
    }

    // ---- Radio / links -------------------------------------------------------

    override suspend fun radio(videoId: String, preferVideo: Boolean): Result<List<Song>> = guard {
        val offline = offlineMode()
        val allowedIds = if (offline) savedSongIds() else null
        // The sonic request is outside the DB transaction: it is a network
        // call and must not hold the snapshot open while it waits.
        val sonic = SubsonicSonic.similarTracks(videoId)
        read { db, gen ->
            val limit = SubsonicSonic.REQUEST_COUNT
            if (offline) {
                val pool = db.querySongsByIds(gen, savedSongIds())
                val seed = pool.firstOrNull { it.id == videoId }
                SubsonicSonic.mergeRadioCandidates(
                    seed = seed,
                    sonic = sonic,
                    allowedIds = allowedIds,
                    limit = limit,
                    local = {
                        val out = LinkedHashMap<String, SubSongRow>()
                        if (seed != null) {
                            out[seed.id] = seed
                            if (seed.genre.isNotBlank()) {
                                pool.filter { it.id != seed.id && it.genre == seed.genre }
                                    .shuffled()
                                    .take(20)
                                    .forEach { out.putIfAbsent(it.id, it) }
                            }
                            if (!seed.artistId.isNullOrBlank()) {
                                pool.filter { it.id != seed.id && it.artistId == seed.artistId }
                                    .shuffled()
                                    .take(15)
                                    .forEach { out.putIfAbsent(it.id, it) }
                            }
                        }
                        pool.shuffled().forEach { out.putIfAbsent(it.id, it) }
                        out.values.toList()
                    },
                ).map { it.toSong() }
            } else {
                val seed = db.querySongById(gen, videoId)
                SubsonicSonic.mergeRadioCandidates(
                    seed = seed,
                    sonic = sonic,
                    allowedIds = null,
                    limit = limit,
                    local = {
                        val out = LinkedHashMap<String, SubSongRow>()
                        if (seed != null) {
                            out[seed.id] = seed
                            if (seed.genre.isNotBlank()) {
                                db.querySongs(
                                    gen,
                                    where = "id<>? AND genre=?",
                                    args = arrayOf(seed.id, seed.genre),
                                    order = "RANDOM()",
                                    limit = 20,
                                ).forEach { out.putIfAbsent(it.id, it) }
                            }
                            if (!seed.artistId.isNullOrBlank()) {
                                db.querySongs(
                                    gen,
                                    where = "id<>? AND artistId=?",
                                    args = arrayOf(seed.id, seed.artistId),
                                    order = "RANDOM()",
                                    limit = 15,
                                ).forEach { out.putIfAbsent(it.id, it) }
                            }
                        }
                        db.querySongs(gen, order = "RANDOM()", limit = 50)
                            .forEach { out.putIfAbsent(it.id, it) }
                        out.values.toList()
                    },
                ).map { it.toSong() }
            }
        }
    }

    override suspend fun findArtistPageId(name: String): Result<String?> = guard {
        read { db, gen ->
            db.queryArtists(
                gen,
                where = "LOWER(name)=LOWER(?)",
                args = arrayOf(name.trim()),
                limit = 1,
            ).firstOrNull()?.id
        }
    }

    override suspend fun trackLinks(videoId: String): Result<Song> = guard {
        read { db, gen ->
            db.querySongById(gen, videoId)?.toSong()
                ?: throw IllegalStateException("Track not found")
        }
    }

    // ---- Browse pages --------------------------------------------------------

    private data class BrowsePageData(
        val header: InnertubeParser.BrowseHeader?,
        val songs: List<Song>,
        val continuation: String?,
        val library: LibraryState?,
        val owned: Boolean?,
        val description: String?,
        val releaseDate: String? = null,
        val recordLabel: String? = null,
        val albumArtist: ArtistRef? = null,
        val albumArtists: List<ArtistRef> = emptyList(),
        val albumType: String? = null,
        val albumPlayCount: Int? = null,
    )

    private fun pageForSongs(
        db: SQLiteDatabase,
        gen: Long,
        browseId: String,
        offset: Int,
    ): BrowsePageData? {
        val pageSize = 200
        val offlineIds = if (offlineMode()) savedSongIds() else null
        val offlineAlbumIds = if (offlineMode()) savedAlbumIds() else null
        fun List<SubSongRow>.visible() = if (offlineIds == null) this else filter { it.id in offlineIds }
        return when {
            browseId == "offline:songs" -> {
                val rows = db.querySongsByIds(gen, offlineIds.orEmpty())
                BrowsePageData(
                    header = InnertubeParser.BrowseHeader(
                        title = "Downloaded songs",
                        subtitle = "${rows.size} songs",
                        thumbnailUrl = rows.firstOrNull()?.let { cover(it.coverArt) },
                    ),
                    songs = rows.map { it.toSong() },
                    continuation = null,
                    library = null,
                    owned = null,
                    description = null,
                )
            }
            browseId == YtMusicRepository.LIKED_MUSIC -> {
                val rows = db.querySongs(
                    gen,
                    where = "starred=1",
                    order = "artist COLLATE NOCASE, album COLLATE NOCASE, disc, track, title COLLATE NOCASE",
                ).visible()
                BrowsePageData(
                    header = InnertubeParser.BrowseHeader(
                        title = "Liked Music",
                        subtitle = "${rows.size} songs",
                        thumbnailUrl = rows.firstOrNull()?.let { cover(it.coverArt) },
                    ),
                    songs = rows.map { it.toSong() },
                    continuation = null,
                    library = null,
                    owned = false,
                    description = null,
                )
            }
            browseId.startsWith("VL") -> {
                val pid = stripVl(browseId)
                val playlist = db.queryPlaylistById(gen, pid) ?: return null
                val entries = db.queryPlaylistSongs(gen, pid)
                    .filter { offlineIds == null || it.second.id in offlineIds }
                BrowsePageData(
                    header = InnertubeParser.BrowseHeader(
                        title = playlist.name,
                        subtitle = playlist.owner.ifBlank { "${entries.size} songs" },
                        thumbnailUrl = cover(playlist.coverArt) ?: entries.firstOrNull()?.second?.let { cover(it.coverArt) },
                    ),
                    songs = entries.map { (pos, row) -> row.toSong(entryToken(pos, row.id)) },
                    continuation = null,
                    library = null,
                    owned = true,
                    description = playlist.comment.takeIf { it.isNotBlank() },
                )
            }
            browseId == "subsonic:tracks" -> {
                val total = if (offlineIds != null) {
                    db.querySongsByIds(gen, offlineIds).size
                } else allSongCount(db, gen)
                val rows = if (offlineIds != null) {
                    db.querySongsByIds(gen, offlineIds).drop(offset).take(pageSize)
                } else {
                    db.querySongs(gen, limit = pageSize, offset = offset)
                }
                BrowsePageData(
                    header = InnertubeParser.BrowseHeader(
                        title = "All tracks",
                        subtitle = "$total songs",
                        thumbnailUrl = firstCover(db, "songs", gen)?.let { cover(it) },
                    ),
                    songs = rows.map { it.toSong() },
                    continuation = if (offset + rows.size < total) makeToken("browse", offset + rows.size, browseId) else null,
                    library = null,
                    owned = null,
                    description = null,
                )
            }
            browseId == "subsonic:random" || browseId == "subsonic:recent" -> {
                val rows = if (offlineIds != null) {
                    db.querySongsByIds(
                        gen,
                        offlineIds,
                        order = if (browseId == "subsonic:random") "RANDOM()"
                        else "COALESCE(NULLIF(created,''),'') DESC, title COLLATE NOCASE",
                        limit = pageSize,
                    )
                } else if (browseId == "subsonic:random") {
                    db.querySongs(gen, order = "RANDOM()", limit = pageSize)
                } else {
                    db.querySongs(
                        gen,
                        order = "COALESCE(NULLIF(created,''),'') DESC, title COLLATE NOCASE",
                        limit = pageSize,
                    )
                }
                val title = if (browseId == "subsonic:random") "Random songs" else "Recently added"
                BrowsePageData(
                    header = InnertubeParser.BrowseHeader(
                        title = title,
                        subtitle = "${rows.size} songs",
                        thumbnailUrl = rows.firstOrNull()?.let { cover(it.coverArt) },
                    ),
                    songs = rows.map { it.toSong() },
                    continuation = null,
                    library = null,
                    owned = null,
                    description = null,
                )
            }
            browseId.startsWith("genre:") -> {
                val genre = browseId.removePrefix("genre:")
                val total = genreCount(db, gen, genre)
                val rows = db.querySongs(
                    gen,
                    where = "genre=?",
                    args = arrayOf(genre),
                    order = "artist COLLATE NOCASE, album COLLATE NOCASE, disc, track, title COLLATE NOCASE",
                    limit = pageSize,
                    offset = offset,
                ).visible()
                BrowsePageData(
                    header = InnertubeParser.BrowseHeader(
                        title = genre,
                        subtitle = "Genre • $total songs",
                        thumbnailUrl = cover(
                            firstCover(db, "albums", gen, "genre=?", arrayOf(genre))
                                ?: firstCover(db, "songs", gen, "genre=?", arrayOf(genre)),
                        ),
                    ),
                    songs = rows.map { it.toSong() },
                    continuation = if (offset + rows.size < total) makeToken("browse", offset + rows.size, browseId) else null,
                    library = null,
                    owned = null,
                    description = null,
                )
            }
            browseId.startsWith("ar-") -> {
                val artist = db.queryArtistById(gen, browseId) ?: return null
                val rows = db.querySongs(
                    gen,
                    where = "artistId=?",
                    args = arrayOf(artist.id),
                    order = "COALESCE(playCount,0) DESC, album COLLATE NOCASE, disc, track, title COLLATE NOCASE",
                ).visible()
                BrowsePageData(
                    header = InnertubeParser.BrowseHeader(
                        title = artist.name,
                        subtitle = "Artist",
                        thumbnailUrl = cover(artist.coverArt),
                    ),
                    songs = rows.map { it.toSong() },
                    continuation = null,
                    library = null,
                    owned = null,
                    description = null,
                )
            }
            else -> {
                val album = db.queryAlbumById(gen, browseId) ?: return null
                val rows = db.querySongs(
                    gen,
                    where = "albumId=?",
                    args = arrayOf(album.id),
                    order = "disc, track, title COLLATE NOCASE",
                ).visible()
                BrowsePageData(
                    header = InnertubeParser.BrowseHeader(
                        title = album.name,
                        subtitle = album.detailHeaderSubtitle(),
                        thumbnailUrl = cover(album.coverArt),
                    ),
                    songs = rows.map { it.toSong() },
                    continuation = null,
                    library = LibraryState(album.id, album.starred),
                    owned = null,
                    description = null,
                    releaseDate = album.releaseDate
                        ?: album.year.takeIf { it > 0 }?.toString(),
                    recordLabel = album.label.realLabel(),
                    albumArtist = album.artistRefs().firstOrNull(),
                    albumArtists = album.artistRefs(),
                    albumType = album.primaryReleaseType(),
                    albumPlayCount = album.playCount,
                )
            }
        }
    }

    override suspend fun browseSongs(browseId: String): Result<YtMusicRepository.SongPage> = guard {
        val page = read { db, gen -> pageForSongs(db, gen, browseId, 0) }
            ?: throw IllegalStateException("Nothing found for $browseId")
        YtMusicRepository.SongPage(
            songs = page.songs,
            continuation = page.continuation,
            library = page.library,
            owned = page.owned,
            header = page.header,
            description = page.description,
            releaseDate = page.releaseDate,
            recordLabel = page.recordLabel,
            albumArtist = page.albumArtist,
            albumArtists = page.albumArtists,
            albumType = page.albumType,
            albumPlayCount = page.albumPlayCount,
        )
    }

    override suspend fun moreSongs(token: String): Result<YtMusicRepository.SongPage> = guard {
        val decoded = parseToken(token) ?: throw IllegalArgumentException("Invalid browse token")
        if (decoded.kind != "browse") throw IllegalArgumentException("Invalid browse token")
        val page = read { db, gen -> pageForSongs(db, gen, decoded.arg, decoded.offset) }
            ?: throw IllegalStateException("Nothing found")
        YtMusicRepository.SongPage(
            songs = page.songs,
            continuation = page.continuation,
            library = null,
            owned = null,
            header = null,
            description = null,
        )
    }

    override suspend fun allSongs(browseId: String): Result<List<Song>> = guard {
        if (browseId.startsWith("radio:")) {
            return@guard radio(browseId.removePrefix("radio:"), false).getOrThrow()
        }
        if (browseId == "offline:songs") {
            return@guard read { db, gen ->
                db.querySongsByIds(gen, savedSongIds()).map { it.toSong() }
            }
        }
        val result = read { db, gen ->
            when {
                browseId == YtMusicRepository.LIKED_MUSIC -> db.querySongs(gen, where = "starred=1").map { it.toSong() }
                browseId.startsWith("VL") -> {
                    val pid = stripVl(browseId)
                    if (db.queryPlaylistById(gen, pid) == null) throw IllegalStateException("Playlist not found")
                    db.queryPlaylistSongs(gen, pid).map { (pos, row) -> row.toSong(entryToken(pos, row.id)) }
                }
                browseId.startsWith("artist:") -> {
                    val id = browseId.removePrefix("artist:")
                    db.querySongs(gen, where = "artistId=?", args = arrayOf(id)).map { it.toSong() }
                }
                browseId.startsWith("shuffle:") -> {
                    val id = browseId.removePrefix("shuffle:")
                    db.querySongs(gen, where = "artistId=?", args = arrayOf(id), order = "RANDOM()").map { it.toSong() }
                }
                browseId.startsWith("genre:") -> {
                    val genre = browseId.removePrefix("genre:")
                    db.querySongs(gen, where = "genre=?", args = arrayOf(genre)).map { it.toSong() }
                }
                browseId == "subsonic:random" ->
                    db.querySongs(gen, order = "RANDOM()", limit = 500).map { it.toSong() }
                browseId == "subsonic:recent" ->
                    db.querySongs(gen, order = "COALESCE(NULLIF(created,''),'') DESC, title COLLATE NOCASE").map { it.toSong() }
                browseId == "subsonic:tracks" -> db.querySongs(gen).map { it.toSong() }
                else -> {
                    val album = db.queryAlbumById(gen, browseId) ?: return@read run {
                        // A raw playlist id without VL is accepted too.
                        if (db.queryPlaylistById(gen, browseId) != null) {
                            db.queryPlaylistSongs(gen, browseId).map { (pos, row) ->
                                row.toSong(entryToken(pos, row.id))
                            }
                        } else {
                            throw IllegalStateException("Nothing found for $browseId")
                        }
                    }
                    db.querySongs(
                        gen,
                        where = "albumId=?",
                        args = arrayOf(album.id),
                        order = "disc, track, title COLLATE NOCASE",
                    ).map { it.toSong() }
                }
            }
        }
        if (offlineMode()) {
            val saved = savedSongIds()
            result.filter { it.videoId in saved }
        } else {
            result
        }
    }

    override suspend fun playlistOwned(browseId: String): Result<Boolean?> = guard {
        val pid = stripVl(browseId)
        read { db, gen ->
            when {
                db.queryPlaylistById(gen, pid) != null -> true
                browseId == YtMusicRepository.LIKED_MUSIC -> false
                browseId.startsWith("VL") -> false
                else -> null
            }
        }
    }

    override suspend fun artistPage(browseId: String): Result<ArtistPage> = artistPage(browseId, landing = false)

    override suspend fun artistLanding(browseId: String): Result<ArtistPage> = artistPage(browseId, landing = true)

    private fun buildLabelPage(db: SQLiteDatabase, gen: Long, label: String): ArtistPage {
        val savedAlbums = if (offlineMode()) savedAlbumIds() else null
        val allAlbums = db.queryAlbums(gen)
        val albums = allAlbums
            .filter { album ->
                (savedAlbums == null || album.id in savedAlbums) &&
                    album.label.orEmpty().split(',').any { it.trim().equals(label.trim(), ignoreCase = true) }
            }
            .let(::albumReleaseOrder)
        val albumIds = albums.map { it.id }
        // Query only this label's albums in bounded chunks. Reading every song
        // and filtering in memory filled a whole-table cursor and hit LMS rows
        // with megabyte comments ("Row too big to fit into CursorWindow").
        val savedSongs = if (offlineMode()) savedSongIds() else null
        val topSongs = LinkedHashMap<String, SubSongRow>()
        albumIds.chunked(500).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            val sql = """SELECT * FROM songs_effective WHERE generation=? AND albumId IN ($placeholders)
                ORDER BY COALESCE(playCount,0) DESC, title COLLATE NOCASE"""
            db.rawQuery(sql, arrayOf(gen.toString()) + chunk.toTypedArray()).use { c ->
                while (c.moveToNext()) {
                    val row = c.toSongRow()
                    if (savedSongs == null || row.id in savedSongs) topSongs[row.id] = row
                }
            }
        }
        val songs = topSongs.values.sortedWith(
            compareByDescending<SubSongRow> { it.playCount }
                .thenBy { it.title.lowercase() },
        )
        val singlesAndEps = albums.filter { it.isSingleOrEp() }
        val fullAlbums = albums.filterNot { it.isSingleOrEp() }
        return ArtistPage(
            songs = songs.map { it.toSong() },
            moreSongsBrowseId = null,
            sections = buildList {
                if (fullAlbums.isNotEmpty()) {
                    add(HomeShelf("Albums", fullAlbums.map { it.toItem(discography = true) }))
                }
                if (singlesAndEps.isNotEmpty()) {
                    add(HomeShelf("Singles & EPs", singlesAndEps.map { it.toItem(discography = true) }))
                }
            },
            thumbnailUrl = albums.firstOrNull()?.let { cover(it.coverArt) },
            name = label,
            description = null,
            subscriberCountText = null,
            monthlyListenerCount = null,
            subscription = null,
            radio = null,
            shuffle = null,
        )
    }

    private suspend fun artistPage(browseId: String, landing: Boolean): Result<ArtistPage> = guard {
        read { db, gen ->
            if (browseId.startsWith("label:")) {
                return@read buildLabelPage(db, gen, browseId.removePrefix("label:"))
            }
            val artist = db.queryArtistById(gen, browseId)
                ?: throw IllegalStateException("Artist not found")
            val savedSongs = if (offlineMode()) savedSongIds() else null
            val savedAlbums = if (offlineMode()) savedAlbumIds() else null
            val artistLike = likeArg("\"${artist.id}\"")
            // Album artist credits can name several artists; every credited
            // album artist belongs on this discography, not only the first id.
            val albums = albumReleaseOrder(
                db.queryAlbums(
                    gen,
                    where = """artistId=? OR artistCredits LIKE ? ESCAPE '\'""",
                    args = arrayOf(artist.id, artistLike),
                ).filter { savedAlbums == null || it.id in savedAlbums },
            )
            val albumIds = albums.mapTo(HashSet()) { it.id }
            // The landing page only needs the top handful; the full page keeps
            // every matching track so Play/Shuffle still queue the artist's
            // whole catalogue while the UI shows the top 20 (BitChord's screen
            // reads that same list for both).
            val topTracks = if (savedSongs != null) {
                val matching = db.querySongsByIds(
                    gen,
                    savedSongs,
                    order = "COALESCE(playCount,0) DESC, COALESCE(NULLIF(played,''),'') DESC, title COLLATE NOCASE",
                ).asSequence().filter { row ->
                    row.artistId == artist.id || row.albumId in albumIds || row.creditedTo(artist.id)
                }
                if (landing) matching.take(6).toList() else matching.toList()
            } else {
                val limitClause = if (landing) "LIMIT 6" else ""
                val sql = """SELECT s.* FROM songs_effective s
                    LEFT JOIN albums al ON al.generation = s.generation AND al.id = s.albumId
                    WHERE s.generation = ? AND (
                        s.artistId = ? OR s.artistCredits LIKE ? ESCAPE '\' OR al.artistId = ?
                    )
                    ORDER BY COALESCE(s.playCount,0) DESC,
                        COALESCE(NULLIF(s.played,''),'') DESC,
                        s.title COLLATE NOCASE
                    $limitClause"""
                db.rawQuery(
                    sql,
                    arrayOf(gen.toString(), artist.id, artistLike, artist.id),
                ).use { c ->
                    val out = ArrayList<SubSongRow>()
                    while (c.moveToNext()) out += c.toSongRow()
                    out
                }
            }
            val thumb = cover(artist.coverArt) ?: albums.firstOrNull()?.let { cover(it.coverArt) }
            val radioSeed = topTracks.firstOrNull()?.id
            val singlesAndEps = albums.filter { it.isSingleOrEp() }
            val fullAlbums = albums.filterNot { it.isSingleOrEp() }
            val similar = if (offlineMode()) emptyList() else decodeArtistCredits(artist.similarArtists)
                .filter { it.browseId != null && it.browseId != artist.id }
                .distinctBy { it.browseId }
                .take(20)
                .mapNotNull { ref ->
                    val id = ref.browseId ?: return@mapNotNull null
                    val row = db.queryArtistById(gen, id)
                    ShelfItem(
                        title = row?.name?.takeIf { it.isNotBlank() } ?: ref.name,
                        subtitle = "Artist",
                        thumbnailUrl = cover(row?.coverArt),
                        videoId = null,
                        browseId = id,
                    )
                }
            ArtistPage(
                songs = topTracks.map { it.toSong() },
                moreSongsBrowseId = null,
                sections = buildList {
                    if (fullAlbums.isNotEmpty()) {
                        add(HomeShelf("Albums", fullAlbums.map { it.toItem(discography = true) }))
                    }
                    if (singlesAndEps.isNotEmpty()) {
                        add(HomeShelf("Singles & EPs", singlesAndEps.map { it.toItem(discography = true) }))
                    }
                    if (similar.isNotEmpty()) {
                        add(HomeShelf("Similar artists", similar))
                    }
                },
                thumbnailUrl = thumb,
                name = artist.name,
                description = artist.biography?.takeIf { it.isNotBlank() },
                subscriberCountText = null,
                monthlyListenerCount = null,
                subscription = SubscriptionState(artist.id, artist.starred),
                radio = radioSeed?.let { WatchTarget(playlistId = "radio:$it", videoId = it) },
                shuffle = WatchTarget(playlistId = "shuffle:${artist.id}"),
            )
        }
    }

    // ---- Ratings / library state --------------------------------------------

    override suspend fun songMenu(videoId: String): Result<SongMenu> = guard {
        val star = read { db, gen -> db.querySongById(gen, videoId)?.starred ?: false }
        SongMenu(
            likeStatus = if (star) LikeStatus.LIKE else LikeStatus.INDIFFERENT,
            inLibrary = star,
            addToLibraryToken = if (star) null else "star:$videoId",
            removeFromLibraryToken = if (star) "unstar:$videoId" else null,
        )
    }

    override suspend fun rate(videoId: String, status: LikeStatus): Result<Unit> = guard {
        val star = status == LikeStatus.LIKE
        try {
            if (star) SubsonicApi.star(videoId) else SubsonicApi.unstar(videoId)
        } catch (e: CancellationException) {
            throw e
        }
        write { db, _ ->
            db.execSQL(
                "UPDATE songs SET starred=? WHERE id=?",
                arrayOf<Any>(if (star) 1 else 0, videoId),
            )
        }
    }

    override suspend fun setLibraryStatus(token: String): Result<Unit> = Result.success(Unit)

    override suspend fun releaseLibraryState(browseId: String): Result<LibraryState?> = guard {
        if (browseId == YtMusicRepository.LIKED_MUSIC || browseId.startsWith("VL")) return@guard null
        read { db, gen ->
            db.queryAlbumById(gen, browseId)?.let { LibraryState(it.id, it.starred) }
        }
    }

    override suspend fun setSaved(playlistId: String, saved: Boolean): Result<Unit> = guard {
        val album = read { db, gen -> db.queryAlbumById(gen, playlistId) }
            ?: read { db, gen ->
                db.queryAlbumById(gen, playlistId.removePrefix("VL"))
            }
        if (album == null) {
            // Playlist save has no Subsonic equivalent; report success without
            // claiming any change so the optimistic UI stays consistent.
            return@guard
        }
        try {
            if (saved) SubsonicApi.star(album.id) else SubsonicApi.unstar(album.id)
        } catch (e: CancellationException) {
            throw e
        }
        write { db, _ ->
            db.execSQL(
                "UPDATE albums SET starred=? WHERE id=?",
                arrayOf<Any>(if (saved) 1 else 0, album.id),
            )
        }
    }

    override suspend fun setSubscribed(channelId: String, subscribed: Boolean): Result<Unit> = guard {
        val id = channelId.removePrefix("UC")
        try {
            if (subscribed) SubsonicApi.star(id) else SubsonicApi.unstar(id)
        } catch (e: CancellationException) {
            throw e
        }
        write { db, _ ->
            db.execSQL(
                "UPDATE artists SET starred=? WHERE id=?",
                arrayOf<Any>(if (subscribed) 1 else 0, id),
            )
        }
    }

    // ---- Playlists -----------------------------------------------------------

    override suspend fun userPlaylists(): Result<List<UserPlaylist>> = guard {
        read { db, gen ->
            db.queryPlaylists(gen).map { row ->
                UserPlaylist(
                    playlistId = row.id,
                    title = row.name,
                    subtitle = if (row.songCount > 0) "${row.songCount} songs" else row.owner,
                    thumbnailUrl = cover(row.coverArt) ?: db.firstPlaylistCover(row.id),
                )
            }
        }
    }

    override suspend fun libraryPlaylists(): Result<List<ShelfItem>> = guard {
        read { db, gen ->
            val likedCount = count(
                db.rawQuery(
                    "SELECT COUNT(*) FROM songs WHERE generation=? AND starred=1",
                    arrayOf(gen.toString()),
                ),
            )
            val likedCover = firstCover(db, "songs", gen, "starred=1")
            val playlists = db.queryPlaylists(gen)
            val likedCard = ShelfItem(
                title = "Liked Music",
                subtitle = "$likedCount songs",
                thumbnailUrl = likedCover?.let { cover(it) },
                videoId = null,
                browseId = YtMusicRepository.LIKED_MUSIC,
            )
            listOf(likedCard) + playlists.map { it.toItem() }
        }
    }

    private suspend fun refreshPlaylistInDb(playlistId: String) {
        val full = try {
            SubsonicApi.getPlaylist(playlistId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return
        }
        val entries = full.arr("entry")
        val ids = entries.mapNotNull { it.str("id") }
        val entrySongs = entries.mapNotNull { entry ->
            val id = entry.str("id") ?: return@mapNotNull null
            SubsonicSync.parseSongRow(
                obj = entry,
                id = id,
                fallbackMbid = null,
                fallbackGenre = "",
            )
        }
        val row = SubPlaylistRow(
            id = playlistId,
            name = full.str("name").orEmpty(),
            comment = full.str("comment").orEmpty(),
            owner = full.str("owner").orEmpty(),
            public = full.bool("public") ?: false,
            songCount = ids.size,
            duration = full.int("duration") ?: entrySongs.sumOf { it.durationSec },
            coverArt = full.str("coverArt"),
            created = full.str("created"),
            changed = full.str("changed"),
        )
        withContext(Dispatchers.IO) {
            val gen = database.activeGeneration()
            if (gen <= 0L) return@withContext
            database.stageBatch(gen) { db ->
                database.insertPlaylists(db, gen, listOf(row))
                if (entrySongs.isNotEmpty()) database.insertSongs(db, gen, entrySongs, replace = false)
                database.insertPlaylistSongs(db, gen, playlistId, ids)
            }
        }
    }

    override suspend fun createPlaylist(
        title: String,
        privacy: PlaylistPrivacy,
        videoIds: List<String>,
    ): Result<String> = guard {
        val id = SubsonicApi.createPlaylist(title, videoIds)
        if (privacy == PlaylistPrivacy.PUBLIC) {
            runCatching { SubsonicApi.updatePlaylist(id, public = true) }
        }
        refreshPlaylistInDb(id)
        id
    }

    override suspend fun addToPlaylist(playlistId: String, videoIds: List<String>): Result<Map<String, String>> = guard {
        val pid = stripVl(playlistId)
        val existingCount = read { db, gen ->
            db.queryPlaylistSongs(gen, pid).size
        }
        SubsonicApi.updatePlaylist(pid, songIdsToAdd = videoIds)
        refreshPlaylistInDb(pid)
        videoIds.mapIndexed { index, songId ->
            songId to entryToken(existingCount + index, songId)
        }.toMap()
    }

    override suspend fun removeFromPlaylist(
        playlistId: String,
        entries: List<Pair<String, String>>,
    ): Result<Unit> = guard {
        val pid = stripVl(playlistId)
        val current = SubsonicApi.getPlaylist(pid).arr("entry").mapNotNull { it.str("id") }
        val used = HashSet<Int>()
        val indexes = ArrayList<Int>()
        entries.forEach { (setVideoId, videoId) ->
            val parsed = parseEntryToken(setVideoId)
            val candidate = parsed?.first?.takeIf {
                it in current.indices && current[it] == videoId && it !in used
            } ?: current.indices.firstOrNull { it !in used && current[it] == videoId }
            if (candidate != null) {
                used += candidate
                indexes += candidate
            }
        }
        if (indexes.isNotEmpty()) {
            SubsonicApi.updatePlaylist(pid, indexesToRemove = indexes.sortedDescending())
            refreshPlaylistInDb(pid)
        }
    }

    override suspend fun playlistEntries(browseId: String): Result<List<Song>> = guard {
        val pid = stripVl(browseId)
        read { db, gen ->
            db.queryPlaylistSongs(gen, pid).map { (pos, row) -> row.toSong(entryToken(pos, row.id)) }
        }
    }

    override suspend fun reorderPlaylist(
        playlistId: String,
        current: List<String>,
        target: List<String>,
    ): Result<Unit> = guard {
        val pid = stripVl(playlistId)
        val targetSongIds = target.mapNotNull { parseEntryToken(it)?.second }
        if (targetSongIds.isEmpty()) return@guard
        val currentCount = SubsonicApi.getPlaylist(pid).arr("entry").size
        SubsonicApi.updatePlaylist(
            pid,
            songIdsToAdd = targetSongIds,
            indexesToRemove = (0 until currentCount).toList(),
        )
        refreshPlaylistInDb(pid)
    }

    override suspend fun renamePlaylist(playlistId: String, title: String): Result<Unit> = guard {
        val pid = stripVl(playlistId)
        SubsonicApi.updatePlaylist(pid, name = title)
        write { db, gen ->
            db.execSQL(
                "UPDATE playlists SET name=? WHERE generation=? AND id=?",
                arrayOf(title, gen.toString(), pid),
            )
        }
    }

    override suspend fun deletePlaylist(playlistId: String): Result<Unit> = guard {
        val pid = stripVl(playlistId)
        SubsonicApi.deletePlaylist(pid)
        write { db, gen ->
            db.execSQL(
                "DELETE FROM playlist_songs WHERE generation=? AND playlistId=?",
                arrayOf(gen.toString(), pid),
            )
            db.execSQL(
                "DELETE FROM playlists WHERE generation=? AND id=?",
                arrayOf(gen.toString(), pid),
            )
        }
    }

    // ---- Mixes (Radio tab) ---------------------------------------------------

    private fun mixItems(db: SQLiteDatabase, gen: Long): List<ShelfItem> = buildList {
        val anySong = db.querySongs(gen, order = "RANDOM()", limit = 1).firstOrNull()
        if (anySong != null) {
            add(
                ShelfItem(
                    title = "Random mix",
                    subtitle = "Local library",
                    thumbnailUrl = cover(anySong.coverArt),
                    videoId = null,
                    browseId = "subsonic:random",
                ),
            )
        }
        val recent = db.querySongs(
            gen,
            order = "COALESCE(NULLIF(created,''),'') DESC, title COLLATE NOCASE",
            limit = 1,
        ).firstOrNull()
        if (recent != null) {
            add(
                ShelfItem(
                    title = "Recently added",
                    subtitle = "Local library",
                    thumbnailUrl = cover(recent.coverArt),
                    videoId = null,
                    browseId = "subsonic:recent",
                ),
            )
        }
        val likedCover = firstCover(db, "songs", gen, "starred=1")
        if (likedCover != null) {
            add(
                ShelfItem(
                    title = "Liked Music",
                    subtitle = "Favorites",
                    thumbnailUrl = cover(likedCover),
                    videoId = null,
                    browseId = YtMusicRepository.LIKED_MUSIC,
                ),
            )
        }
        db.queryGenres(gen).take(6).forEach { genre ->
            add(
                ShelfItem(
                    title = genre,
                    subtitle = "Genre mix",
                    thumbnailUrl = cover(
                        firstCover(db, "albums", gen, "genre=?", arrayOf(genre))
                            ?: firstCover(db, "songs", gen, "genre=?", arrayOf(genre)),
                    ),
                    videoId = null,
                    browseId = "genre:$genre",
                ),
            )
        }
    }

    override suspend fun mixedForYou(): Result<List<ShelfItem>> = guard {
        read { db, gen -> mixItems(db, gen) }
    }

    override suspend fun mixedForYouKeyed(): Result<List<KeyedMix>> = guard {
        read { db, gen -> mixItems(db, gen).map { KeyedMix(it, it.title) } }
    }
}
