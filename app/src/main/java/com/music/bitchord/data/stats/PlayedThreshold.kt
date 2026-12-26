package com.music.bitchord.data.stats

import com.music.bitchord.data.settings.AppSettings

/**
 * Shared arithmetic for deciding when a track counts as played.
 *
 * The same percentage drives local Replay counting, Subsonic's local played
 * state and Subsonic scrobble submission, so those paths cannot drift apart.
 */
object PlayedThreshold {

    fun clampPercent(percent: Int): Int =
        percent.coerceIn(
            AppSettings.MIN_PLAYED_THRESHOLD_PERCENT,
            AppSettings.MAX_PLAYED_THRESHOLD_PERCENT,
        )

    /**
     * Playback position at which a track reaches [percent], rounded down to a
     * whole millisecond. Returns -1 when the duration is unknown.
     */
    fun thresholdMs(durationMs: Long, percent: Int): Long {
        if (durationMs <= 0L) return -1L
        val clamped = clampPercent(percent)
        return (durationMs * clamped) / 100L
    }

    /**
     * Whether playback has reached the configured threshold.
     *
     * A natural end always counts, which is the only trigger at 100% and the
     * fallback when the duration was never known. Otherwise the decision uses
     * the actual playback position, so a pause cannot advance it.
     */
    fun isReached(
        durationMs: Long,
        positionMs: Long,
        percent: Int,
        trackEnded: Boolean = false,
    ): Boolean {
        if (trackEnded) return true
        val clamped = clampPercent(percent)
        if (clamped >= 100 || durationMs <= 0L) return false
        return positionMs.coerceAtLeast(0L) >= thresholdMs(durationMs, clamped)
    }
}
