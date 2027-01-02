package com.music.bitchord.data

import com.music.bitchord.data.model.Account
import com.music.bitchord.data.model.AccountChannel
import com.music.bitchord.data.model.ArtistPage
import com.music.bitchord.data.model.DownloadedCollectionInfo
import com.music.bitchord.data.model.HomeFeed
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.KeyedMix
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.LibraryState
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.MoodGenreSection
import com.music.bitchord.data.model.PlaylistPrivacy
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongMenu
import com.music.bitchord.data.model.UserPlaylist

/**
 * The local-first OpenSubsonic metadata backend. The app installs an
 * implementation backed by its SQLite snapshot; shared code delegates its
 * catalogue calls here whenever [SubsonicBackendHost] is configured.
 */
interface SubsonicBackend {
    val isConfigured: Boolean

    suspend fun home(chipParams: String?): Result<HomeFeed>
    suspend fun homeRecentlyPlayed(): Result<HomeShelf?>
    suspend fun homeSupplement(browseId: String): Result<List<HomeShelf>>
    suspend fun moreHome(token: String): Result<HomeFeed>

    suspend fun history(): Result<List<Song>>
    suspend fun recents(): Result<List<Song>>
    suspend fun removeFromHistory(token: String): Result<Unit>
    suspend fun quickPicks(excludeSongIds: Set<String>, shelves: List<HomeShelf>?): Result<List<Song>>
    suspend fun recentHistory(): Result<List<Song>>

    suspend fun moodAndGenres(): Result<List<MoodGenreSection>>
    suspend fun moodGenreShelves(browseId: String, params: String?): Result<List<HomeShelf>>
    suspend fun moodGenreArtwork(browseId: String, params: String?): Result<String?>

    suspend fun searchPage(query: String, filter: SearchFilter, anonymous: Boolean): Result<YtMusicRepository.SearchPage>
    suspend fun searchContinuation(token: String, filter: SearchFilter): Result<YtMusicRepository.SearchPage>
    suspend fun search(query: String, filter: SearchFilter): Result<List<SearchResult>>
    suspend fun searchSuggestions(input: String): Result<List<String>>
    suspend fun searchTypeahead(input: String): Result<YtMusicRepository.SearchPage>

    suspend fun songInfo(songId: String): Result<SongInfo?>
    /** Byte size of the track's original file in the local snapshot, when known. */
    suspend fun songSize(songId: String): Long?
    /** Track duration in seconds from the local snapshot, when known. */
    suspend fun songDuration(songId: String): Int?

    suspend fun account(): Result<Account>
    suspend fun accountChannels(): Result<List<AccountChannel>>
    suspend fun library(): Result<LibraryPage>
    /** Resolve display metadata for releases downloaded whole, keyed by their saved id. */
    suspend fun downloadedCollectionInfo(ids: List<String>): Result<Map<String, DownloadedCollectionInfo>>
    suspend fun radio(videoId: String, preferVideo: Boolean): Result<List<Song>>
    suspend fun findArtistPageId(name: String): Result<String?>
    suspend fun trackLinks(videoId: String): Result<Song>

    suspend fun browseSongs(browseId: String): Result<YtMusicRepository.SongPage>
    suspend fun moreSongs(token: String): Result<YtMusicRepository.SongPage>
    suspend fun allSongs(browseId: String): Result<List<Song>>
    suspend fun playlistOwned(browseId: String): Result<Boolean?>
    suspend fun artistPage(browseId: String): Result<ArtistPage>
    suspend fun artistLanding(browseId: String): Result<ArtistPage>

    suspend fun songMenu(videoId: String): Result<SongMenu>
    suspend fun rate(videoId: String, status: LikeStatus): Result<Unit>
    suspend fun setLibraryStatus(token: String): Result<Unit>
    suspend fun releaseLibraryState(browseId: String): Result<LibraryState?>
    suspend fun setSaved(playlistId: String, saved: Boolean): Result<Unit>
    suspend fun setSubscribed(channelId: String, subscribed: Boolean): Result<Unit>

    suspend fun userPlaylists(): Result<List<UserPlaylist>>
    suspend fun libraryPlaylists(): Result<List<ShelfItem>>
    suspend fun createPlaylist(title: String, privacy: PlaylistPrivacy, videoIds: List<String>): Result<String>
    suspend fun addToPlaylist(playlistId: String, videoIds: List<String>): Result<Map<String, String>>
    suspend fun removeFromPlaylist(playlistId: String, entries: List<Pair<String, String>>): Result<Unit>
    suspend fun playlistEntries(browseId: String): Result<List<Song>>
    suspend fun reorderPlaylist(playlistId: String, current: List<String>, target: List<String>): Result<Unit>
    suspend fun renamePlaylist(playlistId: String, title: String): Result<Unit>
    suspend fun deletePlaylist(playlistId: String): Result<Unit>

    suspend fun mixedForYou(): Result<List<ShelfItem>>
    suspend fun mixedForYouKeyed(): Result<List<KeyedMix>>
}

object SubsonicBackendHost {
    @Volatile
    var backend: SubsonicBackend? = null
}
