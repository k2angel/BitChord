package com.music.bitchord

import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.stats.PlayedThreshold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayedThresholdTest {

    @Test
    fun `setting defaults to 95 percent and allows 20 to 100`() {
        assertEquals(95, AppSettings.DEFAULT_PLAYED_THRESHOLD_PERCENT)
        assertEquals(20, AppSettings.MIN_PLAYED_THRESHOLD_PERCENT)
        assertEquals(100, AppSettings.MAX_PLAYED_THRESHOLD_PERCENT)
    }

    @Test
    fun `clamp keeps the configured range`() {
        assertEquals(20, PlayedThreshold.clampPercent(0))
        assertEquals(20, PlayedThreshold.clampPercent(19))
        assertEquals(20, PlayedThreshold.clampPercent(20))
        assertEquals(95, PlayedThreshold.clampPercent(95))
        assertEquals(100, PlayedThreshold.clampPercent(100))
        assertEquals(100, PlayedThreshold.clampPercent(101))
    }

    @Test
    fun `threshold uses the configured percentage of the duration`() {
        assertEquals(190_000L, PlayedThreshold.thresholdMs(200_000L, 95))
        assertEquals(40_000L, PlayedThreshold.thresholdMs(200_000L, 20))
        assertEquals(200_000L, PlayedThreshold.thresholdMs(200_000L, 100))
    }

    @Test
    fun `threshold rounds down and clamps percentages`() {
        assertEquals(33L, PlayedThreshold.thresholdMs(100L, 33))
        assertEquals(200_000L, PlayedThreshold.thresholdMs(200_000L, 150))
        assertEquals(40_000L, PlayedThreshold.thresholdMs(200_000L, 1))
    }

    @Test
    fun `threshold is unknown without a duration`() {
        assertEquals(-1L, PlayedThreshold.thresholdMs(0L, 95))
        assertEquals(-1L, PlayedThreshold.thresholdMs(-5L, 95))
    }

    @Test
    fun `position boundary counts only once it is reached`() {
        assertFalse(PlayedThreshold.isReached(200_000L, 189_999L, 95))
        assertTrue(PlayedThreshold.isReached(200_000L, 190_000L, 95))
        assertTrue(PlayedThreshold.isReached(200_000L, 300_000L, 95))
    }

    @Test
    fun `100 percent waits for the natural end`() {
        assertFalse(PlayedThreshold.isReached(200_000L, 200_000L, 100))
        assertTrue(PlayedThreshold.isReached(200_000L, 0L, 100, trackEnded = true))
    }

    @Test
    fun `unknown duration waits for the natural end`() {
        assertFalse(PlayedThreshold.isReached(0L, 120_000L, 20))
        assertTrue(PlayedThreshold.isReached(0L, 0L, 20, trackEnded = true))
    }

    @Test
    fun `natural end counts at any configured threshold`() {
        assertTrue(PlayedThreshold.isReached(200_000L, 0L, 20, trackEnded = true))
        assertTrue(PlayedThreshold.isReached(200_000L, 0L, 95, trackEnded = true))
    }
}
