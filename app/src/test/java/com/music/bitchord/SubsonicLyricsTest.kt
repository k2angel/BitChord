package com.music.bitchord

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.subsonic.SubsonicLyrics
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubsonicLyricsTest {

    private fun parse(json: String): List<LyricLine>? =
        SubsonicLyrics.parse(Json.parseToJsonElement(json).jsonObject)

    @Test
    fun `an instrumental notice is no lyrics`() {
        assertNull(
            parse(
                """
                {"structuredLyrics":[{"synced":true,"line":[
                  {"start":0,"value":"纯音乐，请欣赏"}
                ]}]}
                """.trimIndent(),
            ),
        )
        assertNull(
            parse(
                """
                {"structuredLyrics":[{"synced":true,"line":[
                  {"start":0,"value":"此歌曲为没有填词的纯音乐，请您欣赏"}
                ]}]}
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `the notice with real lyrics is not mistaken for an instrumental`() {
        val lines = parse(
            """
            {"structuredLyrics":[{"synced":true,"line":[
              {"start":0,"value":"纯音乐，请欣赏"},
              {"start":5000,"value":"a real sung line"}
            ]}]}
            """.trimIndent(),
        )!!

        assertEquals(listOf("纯音乐，请欣赏", "a real sung line"), lines.filterNot { it.isGap }.map { it.text })
    }

    @Test
    fun `note-only lines become instrumental breaks`() {
        val lines = parse(
            """
            {"structuredLyrics":[{"synced":true,"line":[
              {"start":0,"value":"♪"},
              {"start":5000,"value":"sung"},
              {"start":9000,"value":" ♪ ♫ "},
              {"start":12000,"value":"♪ la la ♪"}
            ]}]}
            """.trimIndent(),
        )!!

        assertEquals(listOf("", "sung", "", "♪ la la ♪"), lines.map { it.text })
        assertEquals(listOf(true, false, true, false), lines.map { it.isGap })
        assertEquals(9000L, lines[2].timeMs)
    }

    @Test
    fun `timed blank lines are kept as instrumental breaks`() {
        val lines = parse(
            """
            {"structuredLyrics":[{"synced":true,"line":[
              {"start":0,"value":"first"},
              {"start":6000,"value":"   "},
              {"start":12000,"value":"second"}
            ]}]}
            """.trimIndent(),
        )!!

        assertEquals(listOf("first", "", "second"), lines.map { it.text })
        assertEquals(6000L, lines[1].timeMs)
        assertEquals(true, lines[1].isGap)
    }

    @Test
    fun `untimed blank lines are dropped`() {
        val lines = parse(
            """
            {"structuredLyrics":[{"synced":false,"line":[
              {"value":"first"},
              {"value":" "},
              {"value":"second"}
            ]}]}
            """.trimIndent(),
        )!!

        assertEquals(listOf("first", "second"), lines.map { it.text })
        assertEquals(listOf(false, false), lines.map { it.isGap })
    }

    @Test
    fun `all-gap lyrics are no lyrics`() {
        assertNull(
            parse(
                """
                {"structuredLyrics":[{"synced":true,"line":[
                  {"start":0,"value":"♪"}
                ]}]}
                """.trimIndent(),
            ),
        )
        assertNull(
            parse(
                """
                {"structuredLyrics":[{"synced":false,"line":[
                  {"value":"🎶"}
                ]}]}
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `a timed rendition is preferred over an unsynced one`() {
        val lines = parse(
            """
            {"structuredLyrics":[
              {"synced":false,"line":[{"value":"plain"}]},
              {"synced":true,"line":[{"start":1000,"value":"timed"}]}
            ]}
            """.trimIndent(),
        )!!

        assertEquals(listOf("timed"), lines.map { it.text })
        assertEquals(1000L, lines.single().timeMs)
    }

    @Test
    fun `an instrumental rendition falls through to the next candidate`() {
        val lines = parse(
            """
            {"structuredLyrics":[
              {"synced":true,"line":[{"start":0,"value":"纯音乐，请欣赏"}]},
              {"synced":true,"line":[{"start":1000,"value":"actual words"}]}
            ]}
            """.trimIndent(),
        )!!

        assertEquals(listOf("actual words"), lines.map { it.text })
    }

    @Test
    fun `a long intro gets an instrumental gap`() {
        val withIntro = parse(
            """
            {"structuredLyrics":[{"synced":true,"line":[
              {"start":6000,"value":"first sung line"}
            ]}]}
            """.trimIndent(),
        )!!

        assertEquals(2, withIntro.size)
        assertEquals(true, withIntro[0].isGap)
        assertEquals(0L, withIntro[0].timeMs)
        assertEquals("first sung line", withIntro[1].text)
        assertEquals(6000L, withIntro[1].timeMs)
    }
}
