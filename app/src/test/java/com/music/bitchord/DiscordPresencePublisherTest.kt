package com.music.bitchord

import com.music.bitchord.data.discord.DiscordPresence
import com.music.bitchord.data.discord.DiscordPresencePublisher
import com.my.kizzy.rpc.KizzyRPC
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordPresencePublisherTest {
    private fun presence(songId: String) =
        DiscordPresence(
            songId = songId,
            albumMusicBrainzId = null,
            name = "BitChord",
            details = songId,
            state = "Artist",
            largeText = null,
            buttons = null,
            type = KizzyRPC.Type.LISTENING,
            statusDisplayType = KizzyRPC.StatusDisplayType.STATE,
            status = "online",
            since = 1L,
            startTime = 1L,
            endTime = 2L,
        )

    private fun publisherScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Test
    fun `latest presence wins while an earlier send is in flight`() = runBlocking {
        val scope = publisherScope()
        try {
            val sent = mutableListOf<String>()
            val releaseFirst = CompletableDeferred<Unit>()
            val publisher =
                DiscordPresencePublisher(
                    scope = scope,
                    send = { present ->
                        sent += present.songId
                        if (present.songId == "one") releaseFirst.await()
                    },
                    clear = {},
                    dispatcher = Dispatchers.Unconfined,
                )

            publisher.show(presence("one"))
            publisher.show(presence("two"))
            publisher.show(presence("three"))
            releaseFirst.complete(Unit)
            yield()

            assertEquals(listOf("one", "three"), sent)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `clear is serialized after the presence already being sent`() = runBlocking {
        val scope = publisherScope()
        try {
            val events = mutableListOf<String>()
            val releaseFirst = CompletableDeferred<Unit>()
            val publisher =
                DiscordPresencePublisher(
                    scope = scope,
                    send = { present ->
                        events += "show:${present.songId}"
                        releaseFirst.await()
                    },
                    clear = { events += "clear" },
                    dispatcher = Dispatchers.Unconfined,
                )

            publisher.show(presence("one"))
            publisher.clear()
            releaseFirst.complete(Unit)
            yield()

            assertEquals(listOf("show:one", "clear"), events)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `reset drops pending sends before a new session starts`() = runBlocking {
        val scope = publisherScope()
        try {
            val sent = mutableListOf<String>()
            val releaseFirst = CompletableDeferred<Unit>()
            val publisher =
                DiscordPresencePublisher(
                    scope = scope,
                    send = { present ->
                        sent += present.songId
                        if (present.songId == "one") releaseFirst.await()
                    },
                    clear = {},
                    dispatcher = Dispatchers.Unconfined,
                )

            publisher.show(presence("one"))
            publisher.show(presence("two"))
            publisher.reset()
            publisher.show(presence("three"))
            releaseFirst.complete(Unit)
            yield()

            assertEquals(listOf("one", "three"), sent)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a failed send does not block the next presence`() = runBlocking {
        val scope = publisherScope()
        try {
            val sent = mutableListOf<String>()
            val errors = mutableListOf<String>()
            val publisher =
                DiscordPresencePublisher(
                    scope = scope,
                    send = { present ->
                        if (present.songId == "bad") error("boom")
                        sent += present.songId
                    },
                    clear = {},
                    onError = { errors += it.message.orEmpty() },
                    dispatcher = Dispatchers.Unconfined,
                )

            publisher.show(presence("bad"))
            publisher.show(presence("good"))
            yield()

            assertTrue(errors.contains("boom"))
            assertEquals(listOf("good"), sent)
        } finally {
            scope.cancel()
        }
    }
}
