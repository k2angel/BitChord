package com.music.bitchord

import com.music.bitchord.ui.replay.year.ReplayClipSource
import com.music.bitchord.ui.replay.year.replayClipSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplayYearAudioTest {

    private fun streamUrl(id: String) = "https://music.example/rest/stream.view?id=$id"

    @Test
    fun `a server track streams from the configured Subsonic server`() {
        val source = replayClipSource(
            songId = "track-42",
            localUri = null,
            savedUri = null,
            subsonicConfigured = true,
            subsonicStreamUrl = ::streamUrl,
        )

        assertEquals(ReplayClipSource.Subsonic(streamUrl("track-42")), source)
    }

    @Test
    fun `a Subsonic id shaped like a YouTube id is still a server track`() {
        val youtubeShaped = "abcdefghijk"

        val source = replayClipSource(
            songId = youtubeShaped,
            localUri = null,
            savedUri = null,
            subsonicConfigured = true,
            subsonicStreamUrl = ::streamUrl,
        )

        assertEquals(ReplayClipSource.Subsonic(streamUrl(youtubeShaped)), source)
    }

    @Test
    fun `without Subsonic a YouTube id uses the YouTube source`() {
        val source = replayClipSource(
            songId = "abcdefghijk",
            localUri = null,
            savedUri = null,
            subsonicConfigured = false,
            subsonicStreamUrl = ::streamUrl,
        )

        assertEquals(ReplayClipSource.YouTube("abcdefghijk"), source)
    }

    @Test
    fun `without Subsonic an unknown id has no clip source`() {
        val source = replayClipSource(
            songId = "track-42",
            localUri = null,
            savedUri = null,
            subsonicConfigured = false,
            subsonicStreamUrl = ::streamUrl,
        )

        assertNull(source)
    }

    @Test
    fun `a downloaded file wins over the configured server`() {
        val source = replayClipSource(
            songId = "track-42",
            localUri = null,
            savedUri = "content://downloads/track-42.mp3",
            subsonicConfigured = true,
            subsonicStreamUrl = ::streamUrl,
        )

        assertEquals(ReplayClipSource.Local("content://downloads/track-42.mp3"), source)
    }

    @Test
    fun `an explicit local uri wins over the configured server`() {
        val source = replayClipSource(
            songId = "track-42",
            localUri = "file:///music/track-42.flac",
            savedUri = "content://downloads/track-42.mp3",
            subsonicConfigured = true,
            subsonicStreamUrl = ::streamUrl,
        )

        assertEquals(ReplayClipSource.Local("file:///music/track-42.flac"), source)
    }

    @Test
    fun `a local file id is played directly`() {
        val source = replayClipSource(
            songId = "content://media/audio/7",
            localUri = null,
            savedUri = null,
            subsonicConfigured = true,
            subsonicStreamUrl = ::streamUrl,
        )

        assertEquals(ReplayClipSource.Local("content://media/audio/7"), source)
    }

    @Test
    fun `an addon source track is not sent to Subsonic`() {
        val source = replayClipSource(
            songId = "src:addon::track-1",
            localUri = null,
            savedUri = null,
            subsonicConfigured = true,
            subsonicStreamUrl = ::streamUrl,
            isSourceTrack = true,
        )

        assertNull(source)
    }
}
