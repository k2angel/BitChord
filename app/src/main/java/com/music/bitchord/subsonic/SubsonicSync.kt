package com.music.bitchord.subsonic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.ReplayGain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Serializes the full-sync generation swap with a delivered scrobble's
 * snapshot update. Pending rows themselves live outside the snapshot, so sync
 * does not need to block while they exist; only the transaction that folds an
 * accepted listen into the current generation has to see a stable snapshot.
 */
internal object SubsonicSyncGate {
    val mutex = Mutex()
}

data class SyncProgress(
    val running: Boolean = false,
    val stage: String = "",
    val current: Int = 0,
    val detail: String = "",
    val error: String? = null,
    val lastSuccessAt: Long = 0L,
)

/**
 * Manual full-library sync. Reads the whole OpenSubsonic catalogue into a
 * staging generation and swaps it in atomically only after every page and
 * every playlist succeeded. Failure or cancellation leaves the previous
 * snapshot untouched.
 */
object SubsonicSync {
    private const val PAGE = 1000

    private val _progress = MutableStateFlow(SyncProgress())
    val progress: StateFlow<SyncProgress> = _progress.asStateFlow()

    private val _localPlayRevision = MutableStateFlow(0L)
    /** Bumped whenever the pending-play overlay or a confirmed local play changes. */
    val localPlayRevision: StateFlow<Long> = _localPlayRevision.asStateFlow()

    fun notifyLocalPlayChanged() {
        _localPlayRevision.update { it + 1L }
    }

    private var job: Job? = null
    private val syncScope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private lateinit var database: SubsonicDatabase

    fun init(db: SubsonicDatabase) {
        database = db
        _progress.value = SyncProgress(lastSuccessAt = db.lastSyncAt())
    }

    fun start(scope: CoroutineScope, onFinished: (Boolean) -> Unit = {}) {
        if (job?.isActive == true) return
        val generation = database.nextGeneration()
        val previousSuccessAt = _progress.value.lastSuccessAt.takeIf { it > 0L } ?: database.lastSyncAt()
        job = syncScope.launch {
            SubsonicSyncGate.mutex.withLock {
                var committed = false
                try {
                    _progress.value = SyncProgress(running = true, stage = "Preparing")
                    database.stageStart(generation)
                    syncInto(generation)
                    database.commitGeneration(generation, SubsonicConfig.baseUrl)
                    committed = true
                    runCatching { SubsonicReplayImport.syncFromSnapshotLocked() }
                    _progress.value = SyncProgress(
                        running = false,
                        stage = "Done",
                        lastSuccessAt = System.currentTimeMillis(),
                    )
                    onFinished(true)
                } catch (e: CancellationException) {
                    _progress.value = SyncProgress(
                        running = false,
                        stage = "Cancelled",
                        lastSuccessAt = previousSuccessAt,
                    )
                    onFinished(false)
                    throw e
                } catch (e: Throwable) {
                    _progress.value = SyncProgress(
                        running = false,
                        stage = "Failed",
                        error = e.message ?: e.javaClass.simpleName,
                        lastSuccessAt = previousSuccessAt,
                    )
                    onFinished(false)
                } finally {
                    if (!committed) runCatching { database.abortGeneration(generation) }
                }
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    /** Forgets the stored library snapshot (used when disconnecting the server). */
    fun clearSnapshot() {
        if (!::database.isInitialized) return
        runCatching { database.clearSnapshot() }
        notifyLocalPlayChanged()
        _progress.value = SyncProgress()
    }

    private suspend fun syncInto(generation: Long) {
        update("Reading favourites")
        val starred = SubsonicApi.getStarred2()
        val starredSongs = starred.arr("song").mapNotNull { it.str("id") }.toSet()
        val starredAlbums = starred.arr("album").mapNotNull { it.str("id") }.toSet()
        val starredArtists = starred.arr("artist").mapNotNull { it.str("id") }.toSet()

        val albumMbid = HashMap<String, String?>()
        val albumGenre = HashMap<String, String>()
        val albumYear = HashMap<String, Int>()

        // --- Artists ---
        var offset = 0
        var seen = HashSet<String>()
        while (true) {
            val result = SubsonicApi.search3("", PAGE, offset, 0, 0, 0, 0)
            val rows = result.arr("artist")
            if (rows.isEmpty()) break
            val parsedArtists = rows.mapNotNull { obj ->
                val id = obj.str("id") ?: return@mapNotNull null
                SubArtistRow(
                    id = id,
                    name = obj.str("name").orEmpty(),
                    sortName = obj.str("sortName").orEmpty(),
                    coverArt = obj.str("coverArt"),
                    musicBrainzId = obj.str("musicBrainzId")?.takeIf { it.isNotBlank() },
                    albumCount = obj.int("albumCount") ?: 0,
                    starred = id in starredArtists,
                )
            }
            // OpenSubsonic artist metadata (biography + MBID when search3 lacks it).
            val artists = parsedArtists.mapLimited(12) { artist ->
                val info = SubsonicApi.getArtistInfo2(artist.id) ?: return@mapLimited artist
                val similar = artistRefsOfArray(info.arr("similarArtist"))
                    .map { it.copy(name = it.name.trim()) }
                    .filter { it.name.isNotBlank() && it.browseId != null }
                    .distinctBy { it.browseId ?: it.name }
                artist.copy(
                    biography = info.str("biography")?.takeIf { it.isNotBlank() } ?: artist.biography,
                    musicBrainzId = artist.musicBrainzId
                        ?: info.str("musicBrainzId")?.takeIf { it.isNotBlank() },
                    similarArtists = encodeArtistCredits(similar) ?: artist.similarArtists,
                )
            }
            database.stageBatch(generation) { db -> database.insertArtists(db, generation, artists) }
            offset += PAGE
            val fresh = artists.any { it.id !in seen }
            seen.addAll(artists.map { it.id })
            update("Artists", offset, "${seen.size} scanned")
            if (rows.size < PAGE || !fresh) break
        }

        // --- Albums ---
        offset = 0
        seen = HashSet()
        while (true) {
            val result = SubsonicApi.search3("", 0, 0, PAGE, offset, 0, 0)
            val rows = result.arr("album")
            if (rows.isEmpty()) break
            val parsedAlbums = rows.mapNotNull { obj ->
                val id = obj.str("id") ?: return@mapNotNull null
                val mbid = obj.str("musicBrainzId")?.takeIf { it.isNotBlank() }
                val genre = genreOf(obj)
                val releaseDateObj = obj["releaseDate"] as? JsonObject
                val originalDateObj = obj["originalReleaseDate"] as? JsonObject
                val releaseDate = dateStringOf(releaseDateObj) ?: dateStringOf(originalDateObj)
                val year = obj.int("year")?.takeIf { it > 0 }
                    ?: releaseDateObj?.int("year")?.takeIf { it > 0 }
                    ?: originalDateObj?.int("year")?.takeIf { it > 0 }
                    ?: 0
                val labels = obj.arr("recordLabels")
                    .mapNotNull { it.str("name")?.trim()?.takeIf { name ->
                        name.isNotBlank() &&
                            !name.equals("[no label]", ignoreCase = true) &&
                            !name.equals("no label", ignoreCase = true)
                    } }
                    .distinct()
                    .joinToString(", ")
                    .takeIf { it.isNotBlank() }
                val releaseTypes = (obj["releaseTypes"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { t -> t.isNotBlank() } }
                    ?.joinToString(",")
                    .orEmpty()
                val artistRefs = artistRefsOf(obj)
                albumMbid[id] = mbid
                if (genre.isNotBlank()) albumGenre[id] = genre
                if (year > 0) albumYear[id] = year
                SubAlbumRow(
                    id = id,
                    name = obj.str("name").orEmpty(),
                    artist = obj.str("artist")?.takeIf { it.isNotBlank() }
                        ?: obj.str("displayArtist")?.takeIf { it.isNotBlank() }
                        ?: artistRefs.firstOrNull()?.name.orEmpty(),
                    artistId = obj.str("artistId")?.takeIf { it.isNotBlank() }
                        ?: obj.str("displayArtistId")?.takeIf { it.isNotBlank() }
                        ?: artistRefs.firstOrNull()?.browseId,
                    coverArt = obj.str("coverArt"),
                    musicBrainzId = mbid,
                    year = year,
                    genre = genre,
                    songCount = obj.int("songCount") ?: 0,
                    duration = obj.int("duration") ?: 0,
                    created = obj.str("created"),
                    starred = id in starredAlbums,
                    releaseDate = releaseDate,
                    label = labels,
                    releaseTypes = releaseTypes,
                    playCount = obj.int("playCount") ?: 0,
                    artistCredits = encodeArtistCredits(artistRefs),
                )
            }
            // OpenSubsonic album info supplies the release MBID on servers
            // whose search payload omits it.
            val albums = parsedAlbums.mapLimited(8) { album ->
                if (!album.musicBrainzId.isNullOrBlank()) return@mapLimited album
                val info = SubsonicApi.getAlbumInfo2(album.id) ?: return@mapLimited album
                val mbid = info.str("musicBrainzId")?.takeIf { it.isNotBlank() } ?: return@mapLimited album
                album.copy(musicBrainzId = mbid)
            }
            albums.forEach { album ->
                if (!album.musicBrainzId.isNullOrBlank()) albumMbid[album.id] = album.musicBrainzId
            }
            database.stageBatch(generation) { db -> database.insertAlbums(db, generation, albums) }
            offset += PAGE
            val fresh = albums.any { it.id !in seen }
            seen.addAll(albums.map { it.id })
            update("Albums", offset, "${seen.size} scanned")
            if (rows.size < PAGE || !fresh) break
        }

        // --- Songs ---
        offset = 0
        seen = HashSet()
        while (true) {
            val result = SubsonicApi.search3("", 0, 0, 0, 0, PAGE, offset)
            val rows = result.arr("song")
            if (rows.isEmpty()) break
            val parsedSongs = rows.mapNotNull { obj ->
                val id = obj.str("id") ?: return@mapNotNull null
                val albumId = obj.str("albumId")
                parseSongRow(
                    obj = obj,
                    id = id,
                    fallbackMbid = albumId?.let { albumMbid[it] },
                    fallbackGenre = albumId?.let { albumGenre[it] }.orEmpty(),
                    fallbackYear = albumId?.let { albumYear[it] } ?: 0,
                ).copy(starred = id in starredSongs)
            }
            // Fill sparse rows with getSong; the bulk search response is
            // already complete, so only genuinely incomplete ones pay a call.
            val songs = parsedSongs.mapLimited(8) { song ->
                if (song.artist.isNotBlank() && song.album.isNotBlank() &&
                    song.durationSec > 0 && song.contentType.isNotBlank()
                ) return@mapLimited song
                val full = SubsonicApi.getSong(song.id) ?: return@mapLimited song
                val enriched = parseSongRow(
                    obj = full,
                    id = song.id,
                    fallbackMbid = song.albumMusicBrainzId,
                    fallbackGenre = song.genre,
                    fallbackYear = song.year,
                )
                enriched.copy(
                    starred = song.starred,
                    played = song.played ?: enriched.played,
                    playCount = maxOf(song.playCount, enriched.playCount),
                    artist = enriched.artist.takeIf { it.isNotBlank() } ?: song.artist,
                    album = enriched.album.takeIf { it.isNotBlank() } ?: song.album,
                    durationSec = enriched.durationSec.takeIf { it > 0 } ?: song.durationSec,
                    contentType = enriched.contentType.takeIf { it.isNotBlank() } ?: song.contentType,
                    replayGain = song.replayGain ?: enriched.replayGain,
                )
            }
            database.stageBatch(generation) { db -> database.insertSongs(db, generation, songs) }
            offset += PAGE
            val fresh = songs.any { it.id !in seen }
            seen.addAll(songs.map { it.id })
            update("Tracks", offset, "${seen.size} scanned")
            if (rows.size < PAGE || !fresh) break
        }

        // --- Playlists ---
        update("Playlists", 0, "reading list")
        val playlists = SubsonicApi.getPlaylists()
        val playlistRows = ArrayList<SubPlaylistRow>()
        val playlistSongs = ArrayList<Pair<String, List<SubSongRow>>>()
        playlists.forEachIndexed { index, p ->
            val id = p.str("id") ?: return@forEachIndexed
            update("Playlists", index, p.str("name").orEmpty())
            val full = runCatching { SubsonicApi.getPlaylist(id) }.getOrNull()
            val songRows = full?.arr("entry").orEmpty().mapNotNull { entry ->
                val songId = entry.str("id") ?: return@mapNotNull null
                val albumId = entry.str("albumId")
                parseSongRow(
                    obj = entry,
                    id = songId,
                    fallbackMbid = albumId?.let { albumMbid[it] },
                    fallbackGenre = albumId?.let { albumGenre[it] }.orEmpty(),
                    fallbackYear = albumId?.let { albumYear[it] } ?: 0,
                ).copy(starred = songId in starredSongs)
            }
            playlistRows += SubPlaylistRow(
                id = id,
                name = p.str("name").orEmpty(),
                comment = p.str("comment").orEmpty(),
                owner = p.str("owner").orEmpty(),
                public = p.bool("public") ?: false,
                songCount = songRows.size,
                duration = p.int("duration") ?: songRows.sumOf { it.durationSec },
                coverArt = p.str("coverArt"),
                created = p.str("created"),
                changed = p.str("changed"),
            )
            playlistSongs += id to songRows
        }
        database.stageBatch(generation) { db ->
            database.insertPlaylists(db, generation, playlistRows)
            playlistSongs.forEach { (id, songs) ->
                // Entries normally exist in search3; INSERT OR IGNORE keeps any
                // straggler playable without overwriting richer metadata.
                database.insertSongs(db, generation, songs, replace = false)
                database.insertPlaylistSongs(db, generation, id, songs.map { it.id })
            }
        }
        update("Done", playlists.size, "")
    }

    private suspend fun <T, R> List<T>.mapLimited(limit: Int, block: suspend (T) -> R): List<R> =
        coroutineScope {
            val semaphore = Semaphore(limit)
            map { item -> async { semaphore.withPermit { block(item) } } }.awaitAll()
        }

    private fun dateStringOf(obj: JsonObject?): String? {
        if (obj == null) return null
        val year = obj.int("year")?.takeIf { it > 0 } ?: return null
        val month = obj.int("month")?.takeIf { it in 1..12 }
        val day = obj.int("day")?.takeIf { it in 1..31 }
        return when {
            month != null && day != null -> "%04d-%02d-%02d".format(java.util.Locale.ROOT, year, month, day)
            month != null -> "%04d-%02d".format(java.util.Locale.ROOT, year, month)
            else -> "%04d".format(java.util.Locale.ROOT, year)
        }
    }

    internal fun parseSongRow(
        obj: JsonObject,
        id: String,
        fallbackMbid: String?,
        fallbackGenre: String,
        fallbackYear: Int = 0,
    ): SubSongRow {
        val genre = genreOf(obj).ifBlank { fallbackGenre }
        val artistRefs = artistRefsOf(obj)
        val primaryArtist = obj.str("artist")?.takeIf { it.isNotBlank() }
            ?: obj.str("displayArtist")?.takeIf { it.isNotBlank() }
            ?: artistRefs.firstOrNull()?.name.orEmpty()
        val artistId = obj.str("artistId")?.takeIf { it.isNotBlank() }
            ?: obj.str("displayArtistId")?.takeIf { it.isNotBlank() }
            ?: artistRefs.firstOrNull()?.browseId
        return SubSongRow(
            id = id,
            title = obj.str("title").orEmpty(),
            artist = primaryArtist,
            artistId = artistId,
            album = obj.str("album").orEmpty(),
            albumId = obj.str("albumId"),
            coverArt = obj.str("coverArt"),
            durationSec = obj.int("duration") ?: 0,
            track = obj.int("track") ?: 0,
            disc = obj.int("discNumber") ?: 0,
            year = obj.int("year")?.takeIf { it > 0 } ?: fallbackYear,
            genre = genre,
            suffix = obj.str("suffix").orEmpty(),
            bitRate = obj.int("bitRate") ?: 0,
            size = obj.long("size") ?: 0L,
            contentType = obj.str("contentType").orEmpty(),
            musicBrainzId = obj.str("musicBrainzId")?.takeIf { it.isNotBlank() },
            albumMusicBrainzId = fallbackMbid,
            starred = false,
            playCount = obj.int("playCount") ?: 0,
            created = obj.str("created"),
            path = obj.str("path"),
            played = obj.str("played")?.takeIf { it.isNotBlank() },
            comment = obj.str("comment").orEmpty().take(SUBSONIC_COMMENT_LIMIT),
            artistCredits = encodeArtistCredits(artistRefs),
            replayGain = parseReplayGain(obj["replayGain"] as? JsonObject),
        )
    }

    /** Reads the OpenSubsonic `replayGain` object; an empty or missing object is no data. */
    internal fun parseReplayGain(obj: JsonObject?): ReplayGain? {
        if (obj == null) return null
        fun number(key: String): Double? =
            (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull()
                ?.takeIf { it.isFinite() }
        val gain = ReplayGain(
            trackGainDb = number("trackGain"),
            albumGainDb = number("albumGain"),
            trackPeak = number("trackPeak"),
            albumPeak = number("albumPeak"),
            baseGainDb = number("baseGain"),
            fallbackGainDb = number("fallbackGain"),
        )
        return gain.takeUnless { it.isEmpty }
    }

    private fun artistRefsOf(obj: JsonObject): List<ArtistRef> = artistRefsOfArray(obj.arr("artists"))

    private fun artistRefsOfArray(artists: List<JsonObject>): List<ArtistRef> =
        artists.mapNotNull { artist ->
            val name = artist.str("name")?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val id = artist.str("id")?.takeIf { it.isNotBlank() }
            ArtistRef(name = name, browseId = id)
        }.distinctBy { it.browseId ?: it.name }

    internal fun genreOf(obj: JsonObject): String {
        obj.str("genre")?.takeIf { it.isNotBlank() }?.let { return it }
        val genres = obj["genres"] as? JsonArray ?: return ""
        return genres.firstNotNullOfOrNull { element ->
            (element as? JsonObject)?.str("name")
                ?: (element as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        }.orEmpty()
    }

    private fun update(stage: String, current: Int = 0, detail: String = "") {
        _progress.value = _progress.value.copy(
            running = true,
            stage = stage,
            current = current,
            detail = detail,
            error = null,
        )
    }
}
