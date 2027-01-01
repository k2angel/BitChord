package com.music.bitchord

import com.music.bitchord.subsonic.SonicSupportCache
import com.music.bitchord.subsonic.SubSongRow
import com.music.bitchord.subsonic.SubsonicSonic
import com.music.bitchord.subsonic.SubsonicSync
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubsonicSonicTest {

    private fun row(id: String): SubSongRow {
        val obj = Json.parseToJsonElement(
            """{"id":"$id","title":"Title $id","artist":"Artist $id"}""",
        ).jsonObject
        return SubsonicSync.parseSongRow(obj, id, fallbackMbid = null, fallbackGenre = "")
    }

    private fun matches(json: String): List<JsonObject> =
        Json.parseToJsonElement(json).jsonObject["sonicMatch"]
            .let { it as JsonArray }
            .mapNotNull { it as? JsonObject }

    @Test
    fun `sonic matches keep the servers similarity order`() {
        val rows = SubsonicSonic.parseMatches(
            matches(
                """{"sonicMatch":[
                    {"entry":{"id":"s2","title":"Two","artist":"B"},"similarity":0.91},
                    {"entry":{"id":"s1","title":"One","artist":"A"},"similarity":0.74}
                ]}""",
            ),
        )

        assertEquals(listOf("s2", "s1"), rows.map { it.id })
        assertEquals("Two", rows[0].title)
        assertEquals("B", rows[0].artist)
    }

    @Test
    fun `malformed sonic matches are skipped`() {
        val rows = SubsonicSonic.parseMatches(
            matches(
                """{"sonicMatch":[
                    {"entry":{"title":"No id"}},
                    {"similarity":0.5},
                    {"entry":{"id":"ok","title":"Kept","artist":"Artist"}}
                ]}""",
            ),
        )

        assertEquals(listOf("ok"), rows.map { it.id })
    }

    @Test
    fun `sonic tracks precede local fallback and duplicates are removed`() {
        val seed = row("seed")
        val sonicA = row("a")
        val sonicB = row("b")
        val local = row("local")
        var localCalls = 0

        val merged = SubsonicSonic.mergeRadioCandidates(
            seed = seed,
            sonic = listOf(sonicA, sonicB, sonicA, seed),
            allowedIds = null,
            limit = 10,
            local = {
                localCalls++
                listOf(local, sonicB)
            },
        )

        assertEquals(listOf("seed", "a", "b", "local"), merged.map { it.id })
        assertEquals(1, localCalls)
    }

    @Test
    fun `sonic tracks fill the limit without asking for local fallback`() {
        var localCalls = 0

        val merged = SubsonicSonic.mergeRadioCandidates(
            seed = row("seed"),
            sonic = listOf(row("a"), row("b"), row("c")),
            allowedIds = null,
            limit = 2,
            local = {
                localCalls++
                listOf(row("local"))
            },
        )

        assertEquals(listOf("seed", "a"), merged.map { it.id })
        assertEquals(0, localCalls)
    }

    @Test
    fun `offline filter applies to sonic and local candidates`() {
        val seed = row("seed")
        val sonicA = row("a")
        val sonicB = row("b")
        val localC = row("c")

        val merged = SubsonicSonic.mergeRadioCandidates(
            seed = seed,
            sonic = listOf(sonicA, sonicB),
            allowedIds = setOf("seed", "b", "c"),
            limit = 10,
            local = { listOf(localC, sonicA) },
        )

        assertEquals(listOf("seed", "b", "c"), merged.map { it.id })
    }

    @Test
    fun `support cache is scoped to the configured server`() {
        val cache = SonicSupportCache()

        assertNull(cache.get("https://first.example"))
        cache.put("https://first.example", true)
        assertTrue(cache.get("https://first.example")!!)
        assertNull(cache.get("https://second.example"))

        cache.put("https://second.example", false)
        assertFalse(cache.get("https://second.example")!!)
        assertTrue(cache.get("https://first.example")!!)
    }
}
