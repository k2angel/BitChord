package com.music.bitchord

import com.music.bitchord.data.model.ReplayGain
import com.music.bitchord.subsonic.SubsonicSync
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubsonicReplayGainTest {

    private fun parse(json: String): ReplayGain? {
        val root = Json.parseToJsonElement(json).jsonObject
        return SubsonicSync.parseReplayGain(root["replayGain"] as? kotlinx.serialization.json.JsonObject)
    }

    @Test
    fun `reads LMS track and album gain values`() {
        val gain = parse("""{"replayGain":{"trackGain":-6.2,"albumGain":-4.8}}""")!!

        assertEquals(-6.2, gain.trackGainDb!!, 0.0)
        assertEquals(-4.8, gain.albumGainDb!!, 0.0)
        assertNull(gain.trackPeak)
    }

    @Test
    fun `reads the full OpenSubsonic replayGain object`() {
        val gain = parse(
            """{"replayGain":{"trackGain":-5.5,"albumGain":-4.1,"trackPeak":0.98,"albumPeak":0.95,"baseGain":1.5,"fallbackGain":-7.0}}""",
        )!!

        assertEquals(ReplayGain(-5.5, -4.1, 0.98, 0.95, 1.5, -7.0), gain)
    }

    @Test
    fun `an empty or absent replayGain object is no data`() {
        assertNull(parse("""{"replayGain":{}}"""))
        assertNull(parse("""{"replayGain":null}"""))
        assertNull(parse("""{}"""))
    }

    @Test
    fun `Subsonic song parsing carries replayGain into the database row`() {
        val obj = Json.parseToJsonElement(
            """{"id":"song-1","title":"Track","artist":"Artist","replayGain":{"trackGain":-7.5}}""",
        ).jsonObject
        val row = SubsonicSync.parseSongRow(obj, "song-1", fallbackMbid = null, fallbackGenre = "")

        assertEquals(-7.5, row.replayGain?.trackGainDb!!, 0.0)
    }
}
