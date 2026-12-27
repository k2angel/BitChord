package com.music.bitchord.data.scrobbling

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.subsonic.SubsonicApi
import com.music.bitchord.subsonic.SubsonicConfig
import com.music.bitchord.subsonic.SubsonicException
import com.music.bitchord.subsonic.SubsonicReplayImport
import com.music.bitchord.subsonic.SubsonicScrobbles
import com.music.bitchord.subsonic.SubsonicSync
import com.music.bitchord.subsonic.SubsonicSyncGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The Android half of durable scrobbling.
 *
 * [ScrobbleOutbox] decides what to keep and when to retry; this object gives it
 * somewhere to keep it, turns a queued row into the provider call it stands for,
 * and asks WorkManager to come back later. Playback hands work to [submitLastFm]
 * and [submitListenBrainz] and never awaits a network response.
 *
 * ## Why WorkManager
 *
 * The app already runs its background work through WorkManager (see
 * [com.music.bitchord.download.PlaylistSync]) and its own configuration, so a
 * one-shot constrained worker is the smallest thing that is still durable
 * across process death and Doze. A coroutine would retry only while the process
 * lived, which is exactly the case a commute tests.
 */
object ScrobbleRetry {
    private const val TAG = "ScrobbleRetry"
    private const val PREFS_NAME = "bitchord_scrobble_outbox"
    private const val PREF_KEY = "pending"
    private const val WORK_NAME = "scrobble-outbox"
    private const val RETRY_BACKOFF_SECONDS = 30L

    /** Its own scope: delivery must outlive a service being torn down. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var outbox: ScrobbleOutbox? = null

    /** Serializes drains so concurrent flushes cannot submit the same row twice. */
    private val flushMutex = Mutex()

    @Volatile
    private var legacySubsonicMigrated = false

    @Volatile
    private var appContext: Context? = null

    /** Called once from [com.music.bitchord.BitChordApplication]. */
    fun install(context: Context) {
        appContext = context.applicationContext
        if (outbox == null) {
            synchronized(this) {
                if (outbox == null) outbox = ScrobbleOutbox(SharedPreferencesStore(context.applicationContext))
            }
        }
    }

    private fun requireOutbox(): ScrobbleOutbox? {
        val existing = outbox
        if (existing != null) return existing
        val context = appContext ?: return null
        install(context)
        return outbox
    }

    /** The account a queued Last.fm listen belongs to, or "" when signed out. */
    fun lastFmAccount(): String {
        val username = AppSettings.lastfmUsername.value.trim()
        if (username.isNotEmpty()) return "lastfm:$username"
        val sessionKey = AppSettings.lastfmSessionKey.value
        return if (sessionKey.isBlank()) "" else "lastfm:${ScrobbleOutbox.fingerprint(sessionKey)}"
    }

    /** The account a queued ListenBrainz listen belongs to, or "" when signed out. */
    fun listenBrainzAccount(): String {
        val token = AppSettings.listenBrainzToken.value
        return if (token.isBlank()) "" else "listenbrainz:${ScrobbleOutbox.fingerprint(token)}"
    }

    /**
     * The account a queued Resonance listen belongs to, or "" when unconfigured.
     *
     * The server, username and API key all identify the destination: a listen
     * queued for one server must never be delivered to another, so all three
     * feed the fingerprint rather than just the key.
     */
    fun resonanceAccount(): String {
        val server = ResonanceManager.normalizeServer(AppSettings.resonanceServer.value)
        val username = AppSettings.resonanceUsername.value.trim()
        val apiKey = AppSettings.resonanceApiKey.value
        if (server.isEmpty() || username.isEmpty() || apiKey.isBlank()) return ""
        return "resonance:${ScrobbleOutbox.fingerprint("$server\u0000$username\u0000$apiKey")}"
    }

    /**
     * Identity of the configured OpenSubsonic server/account.
     *
     * The fallback address is deliberately not part of it: switching between
     * LAN and WAN routes reaches the same server and must keep its backlog.
     * The credential only enters the hash, never the stored account string.
     */
    fun subsonicAccount(): String {
        if (!SubsonicConfig.isConfigured) return ""
        val base = SubsonicConfig.baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return ""
        val identity =
            "$base\u0000${SubsonicConfig.username.trim()}\u0000${SubsonicConfig.mode.name}\u0000${SubsonicConfig.secret}"
        return "subsonic:${ScrobbleOutbox.fingerprint(identity)}"
    }

    /**
     * Queues one Last.fm scrobble, then starts delivery.
     *
     * Suspending on the enqueue is deliberate: the listen is on disk before the
     * caller moves on, so a process death a moment later cannot lose it.
     */
    suspend fun submitLastFm(
        artist: String,
        track: String,
        album: String?,
        durationSeconds: Int?,
        timestampSeconds: Long,
    ) {
        val account = lastFmAccount()
        val box = requireOutbox()
        if (account.isBlank() || box == null) return
        val queued =
            withContext(Dispatchers.IO) {
                box.enqueue(
                    PendingScrobble(
                        provider = ScrobbleProvider.LASTFM,
                        account = account,
                        artist = artist,
                        track = track,
                        album = album,
                        durationSeconds = durationSeconds,
                        timestampSeconds = timestampSeconds,
                        listenedAtSeconds = timestampSeconds,
                        startMs = timestampSeconds * 1000L,
                        endMs = timestampSeconds * 1000L,
                    ),
                )
            }
        if (queued) flushAsync() else scheduleRetry()
    }

    /** Queues one finished ListenBrainz listen, then starts delivery. */
    suspend fun submitListenBrainz(
        song: Song,
        startMs: Long,
        endMs: Long,
        durationMs: Long?,
        primaryArtistOnly: Boolean,
    ) {
        val account = listenBrainzAccount()
        val box = requireOutbox()
        if (account.isBlank() || box == null) return
        val artist = if (primaryArtistOnly) song.artist.primaryArtist() else song.artist
        val durationSeconds = durationMs?.takeIf { it > 0 }?.div(1000)?.toInt()
        val listenedAt = clampListenedAt(startMs / 1000L)
        val queued =
            withContext(Dispatchers.IO) {
                box.enqueue(
                    PendingScrobble(
                        provider = ScrobbleProvider.LISTENBRAINZ,
                        account = account,
                        artist = artist,
                        track = song.title,
                        album = song.albumName,
                        durationSeconds = durationSeconds,
                        timestampSeconds = listenedAt,
                        listenedAtSeconds = listenedAt,
                        startMs = startMs,
                        endMs = endMs,
                    ),
                )
            }
        if (queued) flushAsync() else scheduleRetry()
    }

    /** Queues one finished Resonance listen, then starts delivery. */
    suspend fun submitResonance(
        song: Song,
        startMs: Long,
        endMs: Long,
        durationMs: Long?,
        primaryArtistOnly: Boolean,
    ) {
        val account = resonanceAccount()
        val box = requireOutbox()
        if (account.isBlank() || box == null) return
        val artist = if (primaryArtistOnly) song.artist.primaryArtist() else song.artist
        val durationSeconds = durationMs?.takeIf { it > 0 }?.div(1000)?.toInt()
        val listenedAt = clampListenedAt(startMs / 1000L)
        val queued =
            withContext(Dispatchers.IO) {
                box.enqueue(
                    PendingScrobble(
                        provider = ScrobbleProvider.RESONANCE,
                        account = account,
                        artist = artist,
                        track = song.title,
                        album = song.albumName,
                        durationSeconds = durationSeconds,
                        timestampSeconds = listenedAt,
                        listenedAtSeconds = listenedAt,
                        startMs = startMs,
                        endMs = endMs,
                    ),
                )
            }
        if (queued) flushAsync() else scheduleRetry()
    }

    /** Queues one OpenSubsonic listen and starts delivery. */
    suspend fun submitSubsonic(songId: String, startMs: Long) {
        val account = subsonicAccount()
        if (songId.isBlank() || startMs <= 0L || account.isBlank()) return
        val queued =
            withContext(Dispatchers.IO) {
                SubsonicScrobbles.enqueue(songId, startMs, account)
            }
        if (queued) SubsonicSync.notifyLocalPlayChanged()
        // A duplicate callback can still be followed by a pending row that
        // needs a delivery retry, so always start a pass.
        flushAsync(resetSubsonicBackoff = true)
    }

    /** Starts a delivery pass without blocking the caller. */
    fun flushAsync(resetSubsonicBackoff: Boolean = false) {
        scope.launch { flush(resetSubsonicBackoff) }
    }

    /**
     * Delivers everything that is due, then schedules whatever is left.
     *
     * Reads the accounts at call time rather than caching them: the user may
     * have switched or signed out since the queue was written, and a listen
     * must never be submitted under an account it does not belong to.
     *
     * [resetSubsonicBackoff] is used on app start, network reconnect and
     * before a manual sync: an earlier failed attempt while the server was
     * unreachable must not hold those listens behind hours of backoff once
     * there is a chance to deliver them.
     */
    suspend fun flush(resetSubsonicBackoff: Boolean = false) {
        flushMutex.withLock {
            val box = requireOutbox()
            if (box != null) migrateLegacySubsonic(box)
            val scrobblingAvailable = AppSettings.scrobblingAvailable
            val lastFm =
                if (scrobblingAvailable && AppSettings.lastfmScrobbleEnabled.value) lastFmAccount() else ""
            val listenBrainz =
                if (scrobblingAvailable && AppSettings.listenBrainzEnabled.value) listenBrainzAccount() else ""
            val resonance =
                if (scrobblingAvailable && AppSettings.resonanceEnabled.value) resonanceAccount() else ""
            val accounts =
                buildSet {
                    if (lastFm.isNotBlank()) add(lastFm)
                    if (listenBrainz.isNotBlank()) add(listenBrainz)
                    if (resonance.isNotBlank()) add(resonance)
                }

            var externalRemaining = 0
            if (box != null) {
                // Leftovers from a replaced credential or a sign-out that raced
                // the cleanup: not deliverable, and not something to keep on disk.
                withContext(Dispatchers.IO) { box.retainAccounts(accounts) }
                if (accounts.isNotEmpty()) {
                    val result =
                        box.drain(accounts) { event ->
                            deliver(event)
                        }
                    if (result.sent > 0 || result.dropped > 0) {
                        Log.d(
                            TAG,
                            "scrobble drain: sent=${result.sent} dropped=${result.dropped} retrying=${result.retrying}",
                        )
                    }
                    externalRemaining = result.remaining
                }
            }

            val subsonicRemaining =
                if (SubsonicConfig.isConfigured) {
                    val account = subsonicAccount()
                    if (account.isBlank()) {
                        val removed = SubsonicScrobbles.discardForeign("")
                        if (removed > 0) SubsonicSync.notifyLocalPlayChanged()
                        0
                    } else {
                        drainSubsonic(account, resetSubsonicBackoff)
                    }
                } else {
                    // No configured server owns queued Subsonic plays anymore.
                    if (SubsonicScrobbles.pendingCount() > 0) {
                        SubsonicScrobbles.clearAll()
                        SubsonicSync.notifyLocalPlayChanged()
                    }
                    0
                }

            if (externalRemaining > 0 || subsonicRemaining > 0) scheduleRetry()
        }
    }

    /** Moves the old JSON-backed Subsonic rows into the SQLite queue once. */
    private suspend fun migrateLegacySubsonic(box: ScrobbleOutbox) {
        if (legacySubsonicMigrated) return
        val legacy = box.snapshot().filter { it.provider == ScrobbleProvider.SUBSONIC }
        if (legacy.isNotEmpty()) {
            val account = subsonicAccount()
            var moved = false
            withContext(Dispatchers.IO) {
                legacy.forEach { event ->
                    if (event.account == account && event.songId.isNotBlank() && event.startMs > 0L) {
                        if (SubsonicScrobbles.enqueue(event.songId, event.startMs, event.account)) {
                            moved = true
                        }
                    }
                }
                box.clearProvider(ScrobbleProvider.SUBSONIC)
            }
            if (moved) SubsonicSync.notifyLocalPlayChanged()
        }
        legacySubsonicMigrated = true
    }

    /**
     * Delivers due rows from the SQLite pending queue. One transient failure
     * stops the pass because the whole server is usually unreachable; a
     * permanent rejection drops only that row.
     */
    private suspend fun drainSubsonic(account: String, resetBackoff: Boolean): Int {
        if (resetBackoff) {
            withContext(Dispatchers.IO) { SubsonicScrobbles.resetBackoff(account) }
        }
        val foreignRemoved =
            withContext(Dispatchers.IO) { SubsonicScrobbles.discardForeign(account) }
        if (foreignRemoved > 0) SubsonicSync.notifyLocalPlayChanged()
        val due = SubsonicScrobbles.due(account, System.currentTimeMillis())
        var sent = 0
        var dropped = 0
        for (play in due) {
            val outcome =
                SubsonicSyncGate.mutex.withLock {
                    try {
                        SubsonicApi.scrobble(play.songId, play.startMs, submission = true)
                        val completed =
                            SubsonicReplayImport.completeLocalScrobble(
                                songId = play.songId,
                                startMs = play.startMs,
                                account = play.account,
                            )
                        if (completed) ScrobbleDelivery.Sent
                        else ScrobbleDelivery.Permanent("already handled")
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (failure: SubsonicException) {
                        classifySubsonic(failure)
                    } catch (failure: IOException) {
                        ScrobbleDelivery.Transient(
                            failure.message ?: failure::class.java.simpleName,
                        )
                    } catch (failure: Throwable) {
                        ScrobbleDelivery.Transient(
                            failure.message ?: failure::class.java.simpleName,
                        )
                    }
                }
            when (outcome) {
                ScrobbleDelivery.Sent -> {
                    sent++
                    SubsonicSync.notifyLocalPlayChanged()
                }

                is ScrobbleDelivery.Permanent -> {
                    withContext(Dispatchers.IO) { SubsonicScrobbles.discard(play) }
                    dropped++
                    SubsonicSync.notifyLocalPlayChanged()
                }

                is ScrobbleDelivery.Transient -> {
                    val attempts = play.attempts + 1
                    withContext(Dispatchers.IO) {
                        SubsonicScrobbles.markTransient(
                            play = play,
                            attempts = attempts,
                            nextAttemptAtMs = System.currentTimeMillis() + subsonicBackoffMs(attempts),
                            lastError = outcome.reason,
                        )
                    }
                    break
                }
            }
        }
        if (sent > 0 || dropped > 0) {
            Log.d(TAG, "subsonic scrobble drain: sent=$sent dropped=$dropped")
        }
        return SubsonicScrobbles.pendingCount(account)
    }

    private fun subsonicBackoffMs(attempts: Int): Long {
        val shift = (attempts - 1).coerceIn(0, 12)
        return (30_000L * (1L shl shift)).coerceAtMost(6 * 60 * 60 * 1000L)
    }

    /** Number of listens still waiting, for diagnostics. */
    fun pendingCount(): Int =
        (requireOutbox()?.pendingCount() ?: 0) + SubsonicScrobbles.pendingCount()

    /** Sign-out: the listens belong to the account that just left. */
    fun clearLastFm() {
        requireOutbox()?.clearProvider(ScrobbleProvider.LASTFM)
    }

    fun clearListenBrainz() {
        requireOutbox()?.clearProvider(ScrobbleProvider.LISTENBRAINZ)
    }

    fun clearResonance() {
        requireOutbox()?.clearProvider(ScrobbleProvider.RESONANCE)
    }

    fun clearSubsonic() {
        requireOutbox()?.clearProvider(ScrobbleProvider.SUBSONIC)
        val removed = SubsonicScrobbles.clearAll()
        if (removed > 0) SubsonicSync.notifyLocalPlayChanged()
    }

    fun clearAll() {
        requireOutbox()?.let {
            it.clearProvider(ScrobbleProvider.LASTFM)
            it.clearProvider(ScrobbleProvider.LISTENBRAINZ)
            it.clearProvider(ScrobbleProvider.RESONANCE)
            it.clearProvider(ScrobbleProvider.SUBSONIC)
        }
        if (SubsonicScrobbles.clearAll() > 0) SubsonicSync.notifyLocalPlayChanged()
    }

    private suspend fun deliver(event: PendingScrobble): ScrobbleDelivery =
        when (event.provider) {
            ScrobbleProvider.LASTFM ->
                LastFM
                    .scrobble(
                        artist = event.artist,
                        track = event.track,
                        timestamp = event.timestampSeconds,
                        album = event.album,
                        duration = event.durationSeconds,
                    ).fold(
                        onSuccess = { ScrobbleDelivery.Sent },
                        onFailure = { classifyLastFm(it) },
                    )

            ScrobbleProvider.LISTENBRAINZ -> {
                val token = AppSettings.listenBrainzToken.value
                if (token.isBlank()) {
                    // Signed out between the drain starting and this row.
                    ScrobbleDelivery.Permanent("signed out")
                } else {
                    val code =
                        ListenBrainzManager.submitListen(
                            token = token,
                            artist = event.artist,
                            track = event.track,
                            album = event.album,
                            durationSeconds = event.durationSeconds,
                            startMs = event.startMs,
                            endMs = event.endMs,
                            listenedAtSeconds = event.listenedAtSeconds,
                        )
                    classifyListenBrainz(code)
                }
            }

            ScrobbleProvider.RESONANCE -> {
                val server = AppSettings.resonanceServer.value
                val username = AppSettings.resonanceUsername.value
                val apiKey = AppSettings.resonanceApiKey.value
                if (!ResonanceManager.isConfigured(server, username, apiKey)) {
                    // Disconnected or reconfigured between the drain starting
                    // and this row: there is nowhere to send this.
                    ScrobbleDelivery.Permanent("signed out")
                } else {
                    val code =
                        ResonanceManager.submitListen(
                            server = server,
                            username = username,
                            apiKey = apiKey,
                            artist = event.artist,
                            track = event.track,
                            album = event.album,
                            durationMs = (event.durationSeconds ?: 0).coerceAtLeast(0) * 1000L,
                            listenedAtSeconds = event.listenedAtSeconds,
                        )
                    classifyResonance(code)
                }
            }

            ScrobbleProvider.SUBSONIC ->
                // New Subsonic listens live in the SQLite queue. Legacy JSON
                // rows are migrated before any drain reaches this branch.
                ScrobbleDelivery.Permanent("migrated to sqlite queue")
        }

    /**
     * Turns a Last.fm failure into a retry decision.
     *
     * The numeric codes are Last.fm's own error codes, which arrive as the
     * "status" of [LastFM]'s exception; HTTP statuses arrive the same way. The
     * distinction that matters is whether waiting can ever help: a bad session
     * key or a suspended API key cannot be fixed by retrying, while a service
     * outage or a rate limit can.
     */
    internal fun classifyLastFm(failure: Throwable): ScrobbleDelivery {
        val code = (failure as? LastFM.LastFmException)?.code
        val reason = failure.message ?: failure::class.java.simpleName
        return when {
            code == null -> ScrobbleDelivery.Transient(reason)
            code == 29 || code == 429 -> ScrobbleDelivery.Transient("rate limited", RETRY_AFTER_RATE_LIMIT_MS)
            code == 408 || code in 500..599 -> ScrobbleDelivery.Transient(reason)
            code == 8 || code == 11 || code == 16 -> ScrobbleDelivery.Transient(reason)
            code == 4 || code == 9 || code == 10 || code == 13 || code == 26 ->
                ScrobbleDelivery.Permanent(reason)
            code in 400..499 -> ScrobbleDelivery.Permanent(reason)
            else -> ScrobbleDelivery.Permanent(reason)
        }
    }

    /**
     * Turns an HTTP status into a retry decision for ListenBrainz.
     *
     * A negative code is [ListenBrainzManager.HTTP_TRANSPORT_FAILURE]: the
     * request never got an answer, which is the definition of "try again".
     */
    internal fun classifyListenBrainz(code: Int): ScrobbleDelivery =
        when {
            code in 200..299 -> ScrobbleDelivery.Sent
            code == ListenBrainzManager.HTTP_TRANSPORT_FAILURE -> ScrobbleDelivery.Transient("no response")
            code == 429 -> ScrobbleDelivery.Transient("rate limited", RETRY_AFTER_RATE_LIMIT_MS)
            code == 401 || code == 403 -> ScrobbleDelivery.Permanent("token rejected")
            code == 408 || code in 500..599 -> ScrobbleDelivery.Transient("HTTP $code")
            code in 400..499 -> ScrobbleDelivery.Permanent("HTTP $code")
            else -> ScrobbleDelivery.Transient("HTTP $code")
        }

    /**
     * Turns a Resonance HTTP status into a retry decision.
     *
     * A 401/403/404 means the server, username or API key is wrong — retrying
     * the same request cannot help, and the listener has to fix the settings.
     * A 400 is a malformed listen; anything else 4xx is permanent for the same
     * reason. Timeouts, rate limits and server errors are worth retrying.
     */
    internal fun classifyResonance(code: Int): ScrobbleDelivery =
        when {
            code in 200..299 -> ScrobbleDelivery.Sent
            code == ResonanceManager.HTTP_TRANSPORT_FAILURE -> ScrobbleDelivery.Transient("no response")
            code == 429 -> ScrobbleDelivery.Transient("rate limited", RETRY_AFTER_RATE_LIMIT_MS)
            code == 401 || code == 403 || code == 404 -> ScrobbleDelivery.Permanent("credential rejected")
            code == 408 || code in 500..599 -> ScrobbleDelivery.Transient("HTTP $code")
            code in 400..499 -> ScrobbleDelivery.Permanent("HTTP $code")
            else -> ScrobbleDelivery.Transient("HTTP $code")
        }

    /**
     * Turns an OpenSubsonic failure into a retry decision.
     *
     * Transport errors and server-side failures are worth retrying; bad
     * credentials, an unsupported client/server version and a missing track
     * will not fix themselves by trying again.
     */
    internal fun classifySubsonic(failure: SubsonicException): ScrobbleDelivery {
        val reason = failure.message ?: "Subsonic error"
        failure.httpStatus?.let { status ->
            return when {
                status in 200..299 -> ScrobbleDelivery.Sent
                status == 408 || status == 429 || status in 500..599 ->
                    ScrobbleDelivery.Transient(reason)
                status in 400..499 -> ScrobbleDelivery.Permanent(reason)
                else -> ScrobbleDelivery.Transient(reason)
            }
        }
        return when (failure.code) {
            // Generic missing-parameter/client/server/auth/trial/not-found
            // errors: the same request cannot succeed by retrying unchanged.
            10, 20, 30, 40, 41, 50, 60, 70 -> ScrobbleDelivery.Permanent(reason)
            else -> ScrobbleDelivery.Transient(reason)
        }
    }

    private fun scheduleRetry() {
        val context = appContext ?: return
        val request =
            OneTimeWorkRequestBuilder<ScrobbleRetryWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
        runCatching {
            WorkManager
                .getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }.onFailure { Log.w(TAG, "could not schedule scrobble retry: ${it.message}") }
    }

    /**
     * Nothing before 2005 is a real listen start, and a clock that says 1970 is
     * a clock that has not synced yet. Last.fm and ListenBrainz both reject
     * those, so they are replaced with "now" exactly once, when queuing.
     */
    private fun clampListenedAt(seconds: Long): Long {
        if (seconds >= MIN_LISTEN_TIMESTAMP) return seconds
        return System.currentTimeMillis() / 1000L
    }

    private const val MIN_LISTEN_TIMESTAMP = 1_033_430_400L
    private const val RETRY_AFTER_RATE_LIMIT_MS = 15 * 60 * 1000L

    private class SharedPreferencesStore(
        context: Context,
    ) : ScrobbleStore {
        private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        override fun read(): String? = prefs.getString(PREF_KEY, null)

        override fun write(text: String) {
            // commit(), not apply(): the caller has just accepted a listen and
            // is about to be allowed to move on, so the row has to be on disk
            // when this returns. It runs on an IO dispatcher.
            prefs.edit().putString(PREF_KEY, text).commit()
        }
    }
}

/** WorkManager's wake-up call for a queue that still has listens in it. */
class ScrobbleRetryWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        ScrobbleRetry.install(applicationContext)
        return try {
            ScrobbleRetry.flush(resetSubsonicBackoff = true)
            if (ScrobbleRetry.pendingCount() > 0) Result.retry() else Result.success()
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            throw cancellation
        } catch (failure: IOException) {
            Result.retry()
        }
    }
}
