package com.music.bitchord.ui.screens

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySearchTest {
    private fun item(title: String, subtitle: String = "") =
        ShelfItem(title = title, subtitle = subtitle, thumbnailUrl = null, videoId = null, browseId = title)

    @Test fun blankQueryMatchesEverything() {
        assertTrue(item("Gym").matchesLibraryQuery(""))
        assertTrue(item("Gym").matchesLibraryQuery("   "))
    }

    @Test fun matchesTitleIgnoringCase() {
        assertTrue(item("Late Night Drive").matchesLibraryQuery("night"))
        assertTrue(item("Late Night Drive").matchesLibraryQuery("LATE"))
    }

    @Test fun matchesSubtitle() {
        assertTrue(item("Discovery", "Album • Daft Punk • 2001").matchesLibraryQuery("daft"))
    }

    @Test fun everyWordMustMatchSomewhere() {
        val album = item("Discovery", "Album • Daft Punk")
        assertTrue(album.matchesLibraryQuery("discovery punk"))
        assertFalse(album.matchesLibraryQuery("discovery justice"))
    }

    @Test fun noMatch() {
        assertFalse(item("Workout").matchesLibraryQuery("chill"))
    }

    @Test fun onlyPlaylistsAndAlbumsUseTheNewPage() {
        assertTrue(usesSpotifyStylePage(HomeShelf("Playlists", emptyList())))
        assertTrue(usesSpotifyStylePage(HomeShelf("Albums", emptyList())))
        assertFalse(usesSpotifyStylePage(HomeShelf("Artists", emptyList())))
        assertFalse(usesSpotifyStylePage(HomeShelf("On device", emptyList())))
    }

    @Test fun albumListRowsKeepTheirOwnReleaseType() {
        assertEquals("EP • Artist", libraryListRowSubtitle("EP • Artist", "Album", prefixKind = false))
        assertEquals("Album • Artist", libraryListRowSubtitle("Album • Artist", "Album", prefixKind = false))
        assertEquals("Album", libraryListRowSubtitle("", "Album", prefixKind = false))
    }

    @Test fun playlistListRowsKeepTheirKindPrefix() {
        assertEquals("Playlist • Owner", libraryListRowSubtitle("Owner", "Playlist", prefixKind = true))
        assertEquals("Playlist • Owner", libraryListRowSubtitle("Playlist • Owner", "Playlist", prefixKind = true))
        assertEquals("Playlist", libraryListRowSubtitle("", "Playlist", prefixKind = true))
    }

    @Test fun filtersAShelf() {
        val shelf = listOf(item("Chill Vibes"), item("Gym"), item("Chill Hop"))
        assertEquals(listOf("Chill Vibes", "Chill Hop"), shelf.filter { it.matchesLibraryQuery("chill") }.map { it.title })
    }
}
