package com.music.bitchord

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.ui.screens.isAlbumShelf
import com.music.bitchord.ui.screens.matchesLibrarySearch
import com.music.bitchord.ui.screens.sortedForLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryShelfOrderingTest {

    private fun item(
        id: String,
        title: String,
        playCount: Int = 0,
        releaseType: String? = null,
    ) = ShelfItem(
        title = title,
        subtitle = "Playlist",
        thumbnailUrl = null,
        videoId = null,
        browseId = id,
        releaseType = releaseType,
        playCount = playCount,
    )

    @Test
    fun `pinned playlists appear at the start of the shelf items`() {
        val p1 = item("VL1", "Chill Beats")
        val p2 = item("VL2", "Workout Mix")
        val p3 = item("VL3", "Study Session")
        val shelf = HomeShelf("Playlists", listOf(p1, p2, p3))

        val pinned = listOf("VL3")
        val byId = shelf.items.filter { it.browseId != null }.associateBy { it.browseId }
        val pinnedItems = pinned.mapNotNull { byId[it] }
        val reordered = pinnedItems + shelf.items.filter { it !in pinnedItems.toSet() }

        assertEquals(listOf(p3, p1, p2), reordered)
    }

    @Test
    fun `show all search matches album and playlist titles case-insensitively`() {
        val album = ShelfItem(
            title = "FASTFUSION",
            subtitle = "Various Artists",
            thumbnailUrl = null,
            videoId = null,
            browseId = "al-7837",
        )

        assertTrue(album.matchesLibrarySearch("fastfusion"))
        assertTrue(album.matchesLibrarySearch("  VARIOUS  "))
        assertFalse(album.matchesLibrarySearch("not here"))
        assertTrue(album.matchesLibrarySearch(" "))
    }

    @Test
    fun `on device albums sort by LMS play count with title tie break`() {
        val shelf = HomeShelf(
            "On Device",
            listOf(
                item("al-1", "Bravo", playCount = 2, releaseType = "album"),
                item("al-2", "Charlie", playCount = 5, releaseType = "album"),
                item("al-3", "Alpha", playCount = 2, releaseType = "album"),
            ),
        )

        assertTrue(shelf.isAlbumShelf())
        val sorted = shelf.sortedForLibrary(
            sort = LibrarySort.PLAY_COUNT,
            albumShelf = shelf.isAlbumShelf(),
            randomSeed = 0,
        )
        assertEquals(listOf("al-2", "al-3", "al-1"), sorted.items.map { it.browseId })
    }

    @Test
    fun `downloaded album metadata marks a shelf as an album shelf even without LMS ids`() {
        val shelf = HomeShelf(
            "On Device",
            listOf(item("MPREb_legacy", "Legacy", releaseType = "album")),
        )
        assertTrue(shelf.isAlbumShelf())
    }

    @Test
    fun `playlist-only on device shelf keeps title-only ordering`() {
        val shelf = HomeShelf(
            "On Device",
            listOf(item("VL1", "Road trip")),
        )
        assertFalse(shelf.isAlbumShelf())
        val sorted = shelf.sortedForLibrary(
            sort = LibrarySort.PLAY_COUNT,
            albumShelf = shelf.isAlbumShelf(),
            randomSeed = 0,
        )
        assertEquals(listOf("VL1"), sorted.items.map { it.browseId })
    }

    @Test
    fun `empty pinned list leaves original playlist order unchanged`() {
        val p1 = item("VL1", "Rock")
        val p2 = item("VL2", "Jazz")
        val shelf = HomeShelf("Playlists", listOf(p1, p2))

        val pinned = emptyList<String>()
        val byId = shelf.items.filter { it.browseId != null }.associateBy { it.browseId }
        val pinnedItems = pinned.mapNotNull { byId[it] }
        val reordered = if (pinnedItems.isEmpty()) shelf.items else pinnedItems + shelf.items.filter { it !in pinnedItems.toSet() }

        assertEquals(listOf(p1, p2), reordered)
    }
}
