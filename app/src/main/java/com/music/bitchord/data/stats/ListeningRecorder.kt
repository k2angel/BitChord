package com.music.bitchord.data.stats

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Turns the player's ticking into the numbers [ListeningStats] keeps.
 *
 * ## Why it samples rather than measures
 *
 * The tempting implementation reads the track's position when it ends and calls
 * that the listening. It is wrong in every direction that matters: a track
 * skipped at 0:20 reports twenty seconds it did play, a track seeked back over
 * reports less than it played, a track left paused for an hour reports the same
 * as one played through, and a track the process is killed under reports
 * nothing at all.
 *
 * So this is fed from the service's existing progress sampler, which only ticks
 * while audio is actually coming out, and each tick contributes the *wall-clock*
 * time since the last one to the listening totals. Seeking cannot inflate that
 * time because position is never consulted for it. Pausing cannot inflate it
 * because no tick happens. The gap either side of a pause is capped at
 * [MAX_STEP_MS], which is what stops an hour on the lock screen from arriving
 * as an hour of listening on the first tick after resume.
 *
 * The cost is that the few seconds before the first tick of each track are not
 * counted. That is a systematic undercount of at most one sample interval per
 * track, and it is the right way to be wrong: every alternative overcounts, and
 * a Replay that flatters is worth less than one that is a little shy.
 *
 * ## Minutes and plays are different questions
 *
 * Minutes accumulate continuously. A *play* is counted once, when the configured
 * share of the track has gone by to call it listened to — the same percentage
 * Subsonic uses, read from [AppSettings.playedThresholdPercent] and evaluated
 * against the playback position when one is supplied. At 100%, or when a track
 * has no known length, the play is counted when the track ends naturally
 * instead.
 */
object ListeningRecorder {

    private var currentId: String? = null
    private var currentSong: Song? = null
    private var lastSampleAt: Long = 0L
    private var playedThisTrack: Long = 0L
    private var playCounted = false
    private var samplesSinceFlush = 0

    /**
     * One tick of the player's sampler.
     *
     * [durationMs] is the decoder's figure when it has one; the row's stated
     * runtime stands in until it does. [playbackPositionMs] is the actual
     * playback position when the player can supply one; without it the
     * accumulated listening time stands in. A track with no known length waits
     * for natural completion before counting as a play.
     */
    @Synchronized
    fun onSample(song: Song, durationMs: Long, playbackPositionMs: Long = -1L) {
        val now = System.currentTimeMillis()
        if (song.videoId != currentId) {
            // A new track anchors the clock and contributes nothing yet — see
            // the class note on undercounting.
            currentId = song.videoId
            currentSong = song
            lastSampleAt = now
            playedThisTrack = 0L
            playCounted = false
            countThresholdIfReached(song, durationMs, playbackPositionMs)
            return
        }
        currentSong = song
        if (lastSampleAt == 0L) {
            // Resumed after a pause: anchor again without discarding the time
            // already accumulated for this track.
            lastSampleAt = now
            countThresholdIfReached(song, durationMs, playbackPositionMs)
            return
        }
        val step = (now - lastSampleAt).coerceIn(0L, MAX_STEP_MS)
        lastSampleAt = now
        if (step <= 0L) return
        playedThisTrack += step

        val length = durationMs.takeIf { it > 0 } ?: song.durationMillis()
        val position = playbackPositionMs.takeIf { it >= 0L } ?: playedThisTrack
        val counts = !playCounted && PlayedThreshold.isReached(
            durationMs = length,
            positionMs = position,
            percent = AppSettings.playedThresholdPercent.value,
        )
        if (counts) playCounted = true

        ListeningStats.record(enriched(song), step, counts)

        if (++samplesSinceFlush >= FLUSH_EVERY) {
            samplesSinceFlush = 0
            ListeningStats.flush()
        }
    }

    /**
     * First tick of a track or first tick after a pause: there is no elapsed
     * step to add to the minutes, but a resumed/restored play may already be
     * past the configured position, so the play count is still evaluated.
     */
    private fun countThresholdIfReached(song: Song, durationMs: Long, playbackPositionMs: Long) {
        if (playCounted) return
        val length = durationMs.takeIf { it > 0 } ?: song.durationMillis()
        val position = playbackPositionMs.takeIf { it >= 0L } ?: playedThisTrack
        if (!PlayedThreshold.isReached(length, position, AppSettings.playedThresholdPercent.value)) return
        playCounted = true
        ListeningStats.record(enriched(song), 0L, countsAsPlay = true)
    }

    /**
     * Playback paused. The pause itself is not listening, so the next tick
     * anchors instead of contributing, but the time already accumulated for
     * this track survives for the resume.
     */
    @Synchronized
    fun onPaused() {
        lastSampleAt = 0L
        samplesSinceFlush = 0
        ListeningStats.flush()
    }

    /**
     * The track reached its natural end, which counts as a play even at 100%
     * or when no duration was ever known. Safe to call after the threshold
     * already counted it; the play is only recorded once per playback.
     */
    @Synchronized
    fun onCompleted(song: Song? = null) {
        val completed = currentSong ?: song ?: return
        if (!playCounted) {
            playCounted = true
            ListeningStats.record(enriched(completed), 0L, countsAsPlay = true)
        }
        samplesSinceFlush = 0
        ListeningStats.flush()
    }

    /**
     * Playback stopped or moved on to another track.
     *
     * Forgetting the current track is what makes the *next* tick anchor rather
     * than contribute: without it, a player paused for an afternoon would hand
     * [MAX_STEP_MS] of listening to whatever was on screen when it resumed.
     */
    @Synchronized
    fun onStopped() {
        currentId = null
        currentSong = null
        lastSampleAt = 0L
        playedThisTrack = 0L
        playCounted = false
        samplesSinceFlush = 0
        ListeningStats.flush()
    }

    // ── Filling in what the queue didn't carry ──────────────────────────────

    /**
     * What a lookup found out about a track, by video id.
     *
     * ## Why a lookup is needed at all
     *
     * Most tracks reach the player without an album. A row off the home feed,
     * a search hit, an AutoPlay suggestion — none of them state one, because
     * nothing on those surfaces draws one. That is invisible everywhere else in
     * the app and fatal here: an album chart counted off what the queue carries
     * is empty for almost everybody, and the artist rows have no page to open.
     *
     * The player already asks this same question, but only while its screen is
     * up (see MainActivity's `links`), so listening with the phone in a pocket —
     * which is most listening — would be exactly the listening that went
     * uncredited.
     *
     * One request per track, kept for the life of the process, and the answer is
     * cached a second time by the repository itself.
     */
    private val extras = ConcurrentHashMap<String, Song>()

    /** Ids already sent for, so a track on repeat is asked about once. */
    private val asked = ConcurrentHashMap.newKeySet<String>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * [song] with whatever the lookup has found so far.
     *
     * Returns the song unchanged while the request is in flight rather than
     * holding the sample back: a few seconds filed without an album is a few
     * seconds missing from the album chart, and blocking the sampler on a
     * network call would be a few seconds missing from everything.
     */
    private fun enriched(song: Song): Song {
        extras[song.videoId]?.let { extra ->
            return song.copy(
                artistId = song.artistId ?: extra.artistId,
                albumId = song.albumId ?: extra.albumId,
                albumName = song.albumName ?: extra.albumName,
                // A queue rebuilt from storage can drop the flag; the track's
                // own watch entry states it again. An episode has no album,
                // so it always reaches this lookup.
                isPodcast = song.isPodcast || extra.isPodcast,
            )
        }
        if (song.albumName != null && song.artistId != null) return song
        // Only tracks YouTube can answer for. A file on the device and a
        // source-module track both carry ids this endpoint has never heard of,
        // and asking would be a failed request per play, forever.
        if (song.localUri != null || song.videoId.length != YOUTUBE_ID_LENGTH) return song
        if (asked.add(song.videoId)) {
            scope.launch {
                YtMusicRepository.trackLinks(song.videoId).getOrNull()?.let {
                    extras[song.videoId] = it
                }
            }
        }
        return song
    }

    /**
     * The most a single tick may contribute.
     *
     * A shade over the sampler's interval, so an ordinary tick that arrived late
     * — a busy main thread, a device coming out of doze — is still counted in
     * full, while the unbounded gap across a pause is not.
     */
    private const val MAX_STEP_MS = 8_000L

    /** Six ticks — about half a minute of listening between disk writes. */
    private const val FLUSH_EVERY = 6

    /** What a YouTube video id looks like, and nothing else this app plays does. */
    private const val YOUTUBE_ID_LENGTH = 11
}
