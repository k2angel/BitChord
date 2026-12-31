package com.music.bitchord

import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import com.music.bitchord.data.model.ReplayGain
import com.music.bitchord.playback.replayGainFromMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplayGainTagsTest {

    @Test
    fun `reads replaygain from ID3 TXXX frames`() {
        val metadata = Metadata(
            TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_GAIN", "-6.5 dB"),
            TextInformationFrame("TXXX", "REPLAYGAIN_ALBUM_GAIN", "-4.2 dB"),
            TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_PEAK", "0.987"),
            TextInformationFrame("TXXX", "REPLAYGAIN_ALBUM_PEAK", "0.95"),
        )

        val gain = replayGainFromMetadata(metadata)!!
        assertEquals(ReplayGain(-6.5, -4.2, 0.987, 0.95), gain)
    }

    @Test
    fun `reads replaygain from Vorbis comments`() {
        val metadata = Metadata(
            VorbisComment("replaygain_track_gain", "-7.25 dB"),
            VorbisComment("replaygain_album_gain", "-5.0 dB"),
            VorbisComment("replaygain_track_peak", "0.99"),
            VorbisComment("replaygain_album_peak", "0.92"),
        )

        val gain = replayGainFromMetadata(metadata)!!
        assertEquals(-7.25, gain.trackGainDb!!, 0.0)
        assertEquals(-5.0, gain.albumGainDb!!, 0.0)
        assertEquals(0.99, gain.trackPeak!!, 0.0)
        assertEquals(0.92, gain.albumPeak!!, 0.0)
    }

    @Test
    fun `other tags and malformed values are ignored`() {
        val metadata = Metadata(
            VorbisComment("title", "Song"),
            TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_GAIN", "not a number"),
        )

        assertNull(replayGainFromMetadata(metadata))
        assertNull(replayGainFromMetadata(null))
    }
}
