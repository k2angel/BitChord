package com.music.bitchord.data.model

import kotlinx.serialization.Serializable
import kotlin.math.log10
import kotlin.math.pow

/** Which ReplayGain value a player applies when both are present. */
enum class ReplayGainMode { TRACK, ALBUM }

/** Which gain a track's applied ReplayGain factor came from. */
enum class ReplayGainSource { TRACK, ALBUM, FALLBACK }

/** A track's ReplayGain metadata, in the units OpenSubsonic and tags use. */
@Serializable
data class ReplayGain(
    /** Gain to apply to this track, in dB. */
    val trackGainDb: Double? = null,
    /** Gain to apply to the album this track belongs to, in dB. */
    val albumGainDb: Double? = null,
    /** Linear peak sample of this track (positive; 1.0 is full scale). */
    val trackPeak: Double? = null,
    /** Linear peak sample of the loudest track on the album. */
    val albumPeak: Double? = null,
    /** Format correction (e.g. Ogg Opus output gain), in dB. */
    val baseGainDb: Double? = null,
    /** Fallback gain to apply when the selected mode's gain is missing, in dB. */
    val fallbackGainDb: Double? = null,
) {
    val isEmpty: Boolean
        get() = trackGainDb == null && albumGainDb == null && trackPeak == null &&
            albumPeak == null && baseGainDb == null && fallbackGainDb == null

    /**
     * The linear multiplier to apply for [mode], or null when no gain covers it.
     *
     * The selected gain wins over the fallback. [baseGainDb] is a format
     * correction and is added whenever a gain is applied. A known peak caps a
     * positive gain at `1 / peak` so the gain itself does not clip; the final
     * limiter in [com.music.bitchord.playback.LoudnessProcessor] remains.
     */
    fun applied(mode: ReplayGainMode): AppliedReplayGain? {
        val tagged = when (mode) {
            ReplayGainMode.TRACK -> trackGainDb
            ReplayGainMode.ALBUM -> albumGainDb
        }
        val source = when {
            tagged != null -> when (mode) {
                ReplayGainMode.TRACK -> ReplayGainSource.TRACK
                ReplayGainMode.ALBUM -> ReplayGainSource.ALBUM
            }
            fallbackGainDb != null -> ReplayGainSource.FALLBACK
            else -> return null
        }
        val gainDb = tagged ?: fallbackGainDb ?: return null
        val totalDb = gainDb + (baseGainDb ?: 0.0)
        if (!totalDb.isFinite()) return null
        var factor = 10.0.pow(totalDb / 20.0)
        if (!factor.isFinite() || factor <= 0.0) return null

        var peakLimited = false
        val peak = when (mode) {
            ReplayGainMode.TRACK -> trackPeak
            ReplayGainMode.ALBUM -> albumPeak
        }
        if (peak != null && peak.isFinite() && peak > 0.0) {
            val ceiling = 1.0 / peak
            if (factor > ceiling) {
                factor = ceiling
                peakLimited = true
            }
        }
        factor = factor.coerceIn(MIN_FACTOR, MAX_FACTOR)
        val appliedDb = 20.0 * log10(factor)
        if (!appliedDb.isFinite()) return null
        return AppliedReplayGain(factor.toFloat(), appliedDb, source, peakLimited)
    }

    companion object {
        const val MIN_GAIN_DB = -30.0
        const val MAX_GAIN_DB = 20.0
        val MIN_FACTOR: Double = 10.0.pow(MIN_GAIN_DB / 20.0)
        val MAX_FACTOR: Double = 10.0.pow(MAX_GAIN_DB / 20.0)
    }
}

/** The linear gain chosen for a track, and how it was derived. */
data class AppliedReplayGain(
    val factor: Float,
    /** Gain in dB after base gain, peak limiting and safety clamping. */
    val gainDb: Double,
    val source: ReplayGainSource,
    val peakLimited: Boolean,
)
