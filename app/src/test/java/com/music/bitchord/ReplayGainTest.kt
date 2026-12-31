package com.music.bitchord

import com.music.bitchord.data.model.ReplayGain
import com.music.bitchord.data.model.ReplayGainMode
import com.music.bitchord.data.model.ReplayGainSource
import com.music.bitchord.playback.replayGainFromExtraString
import com.music.bitchord.playback.toExtraString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class ReplayGainTest {

    private fun dbToFactor(db: Double): Double = 10.0.pow(db / 20.0)

    @Test
    fun `track and album modes choose their own gain`() {
        val gain = ReplayGain(trackGainDb = -6.0, albumGainDb = -3.0)

        val track = gain.applied(ReplayGainMode.TRACK)!!
        assertEquals(ReplayGainSource.TRACK, track.source)
        assertEquals(dbToFactor(-6.0), track.factor.toDouble(), 1e-6)
        assertEquals(-6.0, track.gainDb, 1e-6)

        val album = gain.applied(ReplayGainMode.ALBUM)!!
        assertEquals(ReplayGainSource.ALBUM, album.source)
        assertEquals(dbToFactor(-3.0), album.factor.toDouble(), 1e-6)
        assertEquals(-3.0, album.gainDb, 1e-6)
    }

    @Test
    fun `a missing mode gain uses fallback and base gain is added`() {
        val fallback = ReplayGain(fallbackGainDb = -9.0, baseGainDb = 2.0)

        val applied = fallback.applied(ReplayGainMode.ALBUM)!!
        assertEquals(ReplayGainSource.FALLBACK, applied.source)
        assertEquals(-7.0, applied.gainDb, 1e-6)
        assertEquals(dbToFactor(-7.0), applied.factor.toDouble(), 1e-6)
        // The other mode's value is never borrowed to fill a gap.
        assertNull(ReplayGain(trackGainDb = -5.0).applied(ReplayGainMode.ALBUM))
        assertNull(ReplayGain().applied(ReplayGainMode.TRACK))
    }

    @Test
    fun `a positive gain is capped by the track peak`() {
        val applied = ReplayGain(trackGainDb = 10.0, trackPeak = 0.5)
            .applied(ReplayGainMode.TRACK)!!

        assertTrue(applied.peakLimited)
        assertEquals(2.0f, applied.factor, 1e-5f)
        assertEquals(20.0 * kotlin.math.log10(2.0), applied.gainDb, 1e-6)
    }

    @Test
    fun `a negative gain is never peak limited`() {
        val applied = ReplayGain(trackGainDb = -12.0, trackPeak = 0.5)
            .applied(ReplayGainMode.TRACK)!!

        assertFalse(applied.peakLimited)
        assertEquals(dbToFactor(-12.0), applied.factor.toDouble(), 1e-6)
    }

    @Test
    fun `extreme gains are clamped to the safe range`() {
        val loud = ReplayGain(trackGainDb = 100.0).applied(ReplayGainMode.TRACK)!!
        assertEquals(ReplayGain.MAX_GAIN_DB, loud.gainDb, 1e-6)
        val quiet = ReplayGain(trackGainDb = -100.0).applied(ReplayGainMode.TRACK)!!
        assertEquals(ReplayGain.MIN_GAIN_DB, quiet.gainDb, 1e-6)
    }

    @Test
    fun `media item extra string round trips every field`() {
        val gain = ReplayGain(
            trackGainDb = -6.25,
            albumGainDb = -4.5,
            trackPeak = 0.987,
            albumPeak = 1.01,
            baseGainDb = 1.5,
            fallbackGainDb = -8.0,
        )

        assertEquals(gain, replayGainFromExtraString(gain.toExtraString()))
        assertNull(replayGainFromExtraString(null))
        assertNull(replayGainFromExtraString("|||||"))
    }
}
