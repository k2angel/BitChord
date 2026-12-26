package com.music.bitchord.playback

import com.music.bitchord.data.model.QueueEntryIdentity
import com.music.bitchord.data.model.QueueTier

/** Minimal queue row data needed to resolve selected entries back to timeline indices. */
internal data class QueueSelectionEntry(
    val mediaId: String,
    val queueEntryId: String?,
    val queueTier: QueueTier,
    val canonicalIndex: Int?,
    val contextCycleId: Long?,
)

/**
 * Resolves [identities] to indices in [entries].
 *
 * A bounded context (non-null [window]) must register removed upcoming CONTEXT
 * occurrences as excluded so top-up/refill cannot reintroduce them. A flat
 * context (such as an artist's Top Songs queue) has no window and removes its
 * upcoming CONTEXT rows directly.
 */
internal fun resolveQueueSelectionIndices(
    entries: List<QueueSelectionEntry>,
    currentIndex: Int,
    identities: List<QueueEntryIdentity>,
    window: QueueWindow?,
): List<Int> {
    val candidates = HashMap<Pair<String, String?>, MutableList<Int>>()
    entries.forEachIndexed { index, item ->
        candidates.getOrPut(item.mediaId to item.queueEntryId) { mutableListOf() } += index
    }
    val requested = HashSet<QueueEntryIdentity>()
    val indices = mutableListOf<Int>()
    identities.forEach { identity ->
        if (!requested.add(identity)) return@forEach
        // Keyed by both ids, so the row found is that entry's occurrence.
        val index = candidates[identity.mediaId to identity.queueEntryId]
            ?.getOrNull(identity.occurrence) ?: return@forEach
        val item = entries[index]
        if (window != null && index > currentIndex && item.queueTier == QueueTier.CONTEXT) {
            val canonicalIndex = item.canonicalIndex
            val cycleId = item.contextCycleId
            if (canonicalIndex == null || cycleId == null ||
                !window.exclude(QueueWindowEntry(canonicalIndex, cycleId))
            ) return@forEach
        }
        indices += index
    }
    return indices.sorted()
}
