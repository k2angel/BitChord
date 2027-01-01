package com.music.bitchord

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.ui.screens.albumMetadataByBrowseId
import com.music.bitchord.ui.screens.withAlbumMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryDeviceMetadataTest {

    private fun item(
        id: String,
        title: String,
        releaseType: String? = null,
        lastPlayed: String? = null,
        playCount: Int = 0,
    ) = ShelfItem(
        title = title,
        subtitle = "",
        thumbnailUrl = null,
        videoId = null,
        browseId = id,
        releaseDate = if (releaseType == null) null else "2020",
        releaseType = releaseType,
        addedAt = if (releaseType == null) null else "2024-01-01T00:00:00Z",
        lastPlayed = lastPlayed,
        playCount = playCount,
    )

    @Test
    fun `album metadata is read from existing library album cards`() {
        val page = LibraryPage(
            likedSongs = emptyList(),
            librarySongs = emptyList(),
            shelves = listOf(
                HomeShelf("Playlists", listOf(item("VL1", "Playlist"))),
                HomeShelf(
                    "Albums",
                    listOf(
                        item(
                            "al-7",
                            "Seven",
                            releaseType = "album",
                            lastPlayed = "2024-02-01",
                            playCount = 4,
                        ),
                    ),
                ),
            ),
        )

        val metadata = page.albumMetadataByBrowseId()

        assertEquals(setOf("al-7"), metadata.keys)
        assertEquals(4, metadata.getValue("al-7").playCount)
        assertEquals("2024-02-01", metadata.getValue("al-7").lastPlayed)
    }

    @Test
    fun `device item copies album sorting metadata from the library card`() {
        val device = item("al-7", "Seven", releaseType = "album")
        val album = item(
            "al-7",
            "Seven",
            releaseType = "ep",
            lastPlayed = "2024-02-01",
            playCount = 4,
        )

        val merged = device.withAlbumMetadata(album)

        assertEquals("ep", merged.releaseType)
        assertEquals("2024-02-01", merged.lastPlayed)
        assertEquals(4, merged.playCount)
        assertEquals(device.title, merged.title)
        assertEquals(device.browseId, merged.browseId)
    }

    @Test
    fun `missing album metadata leaves the device card untouched`() {
        val device = item("legacy", "Legacy", releaseType = "album")

        val merged = device.withAlbumMetadata(null)

        assertEquals(device, merged)
        assertNull(merged.lastPlayed)
        assertEquals(0, merged.playCount)
    }
}
