package com.music.bitchord

import com.music.bitchord.data.discord.DiscordPresence
import com.music.bitchord.data.discord.DiscordPresencePublisher
import com.my.kizzy.rpc.KizzyRPC
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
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

    private fun TestScope.publisherScope(): CoroutineScope =
        CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())

    @Test
    fun `latest presence wins while an earlier send is in flight`() = runTest {
        val scope = publisherScope()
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
                dispatcher = StandardTestDispatcher(testScheduler),
            )

        publisher.show(presence("one"))
        advanceUntilIdle()
        publisher.show(presence("two"))
        publisher.show(presence("three"))
        releaseFirst.complete(Unit)
        advanceUntilIdle()
        scope.cancel()

        assertEquals(listOf("one", "three"), sent)
    }

    @Test
    fun `clear is serialized after the presence already being sent`() = runTest {
        val scope = publisherScope()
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
                dispatcher = StandardTestDispatcher(testScheduler),
            )

        publisher.show(presence("one"))
        advanceUntilIdle()
        publisher.clear()
        releaseFirst.complete(Unit)
        advanceUntilIdle()
        scope.cancel()

        assertEquals(listOf("show:one", "clear"), events)
    }

    @Test
    fun `reset drops pending sends before a new session starts`() = runTest {
        val scope = publisherScope()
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
                dispatcher = StandardTestDispatcher(testScheduler),
            )

        publisher.show(presence("one"))
        advanceUntilIdle()
        publisher.show(presence("two"))
        publisher.reset()
        publisher.show(presence("three"))
        releaseFirst.complete(Unit)
        advanceUntilIdle()
        scope.cancel()

        assertEquals(listOf("one", "three"), sent)
    }

    @Test
    fun `a failed send does not block the next presence`() = runTest {
        val scope = publisherScope()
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
                dispatcher = StandardTestDispatcher(testScheduler),
            )

        publisher.show(presence("bad"))
        advanceUntilIdle()
        publisher.show(presence("good"))
        advanceUntilIdle()
        scope.cancel()

        assertTrue(errors.contains("boom"))
        assertEquals(listOf("good"), sent)
    }
}
