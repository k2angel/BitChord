package com.music.bitchord.playback

import com.music.bitchord.data.model.QueueEntryIdentity
import com.music.bitchord.data.model.QueueTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueSelectionResolutionTest {

    private fun entry(
        id: String,
        tier: QueueTier = QueueTier.CONTEXT,
        queueEntryId: String? = "entry-$id",
        canonicalIndex: Int? = null,
        cycleId: Long? = null,
    ) = QueueSelectionEntry(
        mediaId = id,
        queueEntryId = queueEntryId,
        queueTier = tier,
        canonicalIndex = canonicalIndex,
        contextCycleId = cycleId,
    )

    @Test
    fun `flat context allows removing upcoming top songs rows`() {
        val entries = listOf(
            entry("now"),
            entry("a"),
            entry("user", tier = QueueTier.USER_QUEUE),
            entry("b"),
        )
        val identities = listOf(
            QueueEntryIdentity("a", "entry-a", 0),
            QueueEntryIdentity("b", "entry-b", 0),
        )

        assertEquals(
            listOf(1, 3),
            resolveQueueSelectionIndices(entries, currentIndex = 0, identities = identities, window = null),
        )
    }

    @Test
    fun `flat context resolves repeated media and queue entry ids by occurrence`() {
        val entries = listOf(
            entry("now"),
            entry("a", queueEntryId = "same"),
            entry("a", queueEntryId = "same"),
        )

        assertEquals(
            listOf(2),
            resolveQueueSelectionIndices(
                entries,
                currentIndex = 0,
                identities = listOf(QueueEntryIdentity("a", "same", 1)),
                window = null,
            ),
        )
    }

    @Test
    fun `bounded context excludes removed upcoming entries from the window`() {
        val window = QueueWindow(3).startAt(0)
        val entries = listOf(
            entry("now", canonicalIndex = 0, cycleId = window.cycleId),
            entry("a", canonicalIndex = 1, cycleId = window.cycleId),
            entry("b", canonicalIndex = 2, cycleId = window.cycleId),
        )

        assertEquals(
            listOf(1, 2),
            resolveQueueSelectionIndices(
                entries,
                currentIndex = 0,
                identities = listOf(
                    QueueEntryIdentity("a", "entry-a", 0),
                    QueueEntryIdentity("b", "entry-b", 0),
                ),
                window = window,
            ),
        )
        assertTrue(window.snapshot().excludedEntries.contains(QueueWindowEntry(1, window.cycleId)))
        assertTrue(window.snapshot().excludedEntries.contains(QueueWindowEntry(2, window.cycleId)))
    }

    @Test
    fun `bounded context rejects rows without canonical identity metadata`() {
        val window = QueueWindow(2).startAt(0)
        val entries = listOf(
            entry("now", canonicalIndex = 0, cycleId = window.cycleId),
            entry("a", canonicalIndex = null, cycleId = null),
        )

        assertTrue(
            resolveQueueSelectionIndices(
                entries,
                currentIndex = 0,
                identities = listOf(QueueEntryIdentity("a", "entry-a", 0)),
                window = window,
            ).isEmpty(),
        )
    }
}
