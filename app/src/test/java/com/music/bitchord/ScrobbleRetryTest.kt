package com.music.bitchord

import com.music.bitchord.data.scrobbling.ScrobbleDelivery
import com.music.bitchord.data.scrobbling.ScrobbleRetry
import com.music.bitchord.subsonic.SubsonicException
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrobbleRetryTest {

    @Test
    fun `subsonic transport and server errors are retried`() {
        val connectionReset = SubsonicException("connection reset")
        val server503 = SubsonicException("Server returned HTTP 503", httpStatus = 503)
        val rateLimited = SubsonicException("Server returned HTTP 429", httpStatus = 429)
        val generic = SubsonicException("generic server error", code = 0)
        assertTrue(ScrobbleRetry.classifySubsonic(connectionReset) is ScrobbleDelivery.Transient)
        assertTrue(ScrobbleRetry.classifySubsonic(server503) is ScrobbleDelivery.Transient)
        assertTrue(ScrobbleRetry.classifySubsonic(rateLimited) is ScrobbleDelivery.Transient)
        assertTrue(ScrobbleRetry.classifySubsonic(generic) is ScrobbleDelivery.Transient)
    }

    @Test
    fun `subsonic auth and not found errors are permanent`() {
        val wrongCredentials = SubsonicException("wrong credentials", code = 40)
        val missingSong = SubsonicException("song not found", code = 70)
        val http401 = SubsonicException("Server returned HTTP 401", httpStatus = 401)
        val http404 = SubsonicException("Server returned HTTP 404", httpStatus = 404)
        assertTrue(ScrobbleRetry.classifySubsonic(wrongCredentials) is ScrobbleDelivery.Permanent)
        assertTrue(ScrobbleRetry.classifySubsonic(missingSong) is ScrobbleDelivery.Permanent)
        assertTrue(ScrobbleRetry.classifySubsonic(http401) is ScrobbleDelivery.Permanent)
        assertTrue(ScrobbleRetry.classifySubsonic(http404) is ScrobbleDelivery.Permanent)
    }
}
