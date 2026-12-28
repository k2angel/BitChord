package com.music.bitchord

import com.music.bitchord.subsonic.subsonicCoverCacheKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubsonicCoverCacheKeyTest {

    @Test
    fun `rotating auth and fallback base share one cache key`() {
        val primary =
            "https://music.example/rest/getCoverArt.view?id=art-42&u=alice&t=token-a&s=salt-a&v=1.16.1&c=BitChord&f=json"
        val fallback =
            "https://fallback.example/rest/getCoverArt.view?id=art-42&u=alice&t=token-b&s=salt-b&v=1.16.1&c=BitChord&f=json"
        val primaryKey = subsonicCoverCacheKey(primary, "https://music.example", "alice")
        val fallbackKey = subsonicCoverCacheKey(fallback, "https://music.example/", "alice")

        assertEquals(primaryKey, fallbackKey)
    }

    @Test
    fun `cover id server and user are part of the identity`() {
        val base = "https://music.example/rest/getCoverArt.view?id=art-1&apiKey=secret&v=1.16.1&c=BitChord&f=json"
        val key = subsonicCoverCacheKey(base, "https://music.example", "alice")

        assertNotEquals(key, subsonicCoverCacheKey(base.replace("art-1", "art-2"), "https://music.example", "alice"))
        assertNotEquals(key, subsonicCoverCacheKey(base, "https://other.example", "alice"))
        assertNotEquals(key, subsonicCoverCacheKey(base, "https://music.example", "bob"))
        assertFalse(key.orEmpty().contains("secret"))
        assertFalse(key.orEmpty().contains("apiKey"))
    }

    @Test
    fun `only configured Subsonic cover requests are rewritten`() {
        assertNull(subsonicCoverCacheKey(null, "https://music.example", "alice"))
        assertNull(subsonicCoverCacheKey("", "https://music.example", "alice"))
        assertNull(
            subsonicCoverCacheKey(
                "https://music.example/rest/getCoverArt.view?v=1.16.1",
                "https://music.example",
                "alice",
            ),
        )
        assertNull(
            subsonicCoverCacheKey(
                "https://music.example/rest/stream.view?id=art-1",
                "https://music.example",
                "alice",
            ),
        )
        assertNull(
            subsonicCoverCacheKey(
                "https://i.ytimg.com/vi/abc/hqdefault.jpg",
                "https://music.example",
                "alice",
            ),
        )
        assertNull(
            subsonicCoverCacheKey(
                "https://music.example/rest/getCoverArt.view?id=art-1",
                "",
                "alice",
            ),
        )
    }
}
