package com.music.bitchord.data.discord

import android.content.Context
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.youTubeThumbnailFallback
import com.my.kizzy.rpc.KizzyRPC
import com.my.kizzy.rpc.RpcImage
import java.util.Locale

/**
 * Publishes what's playing to Discord as a Rich Presence activity.
 *
 * This talks to Discord as a *user*, over the same gateway its own client
 * uses — there is no official API for a third-party app to set a user's
 * presence, so the token in [token] is the account's own bearer token and the
 * socket identifies itself as Discord Android (see [SuperProperties]). That is
 * the only way this feature can exist, and it is why the settings screen warns
 * about it before asking for a login.
 *
 * The presence Discord renders from one [updateSong] call:
 *
 * ```
 *   Listening to BitChord          <- activityName, or the app's own name
 *   ┌────┐  Song title             <- details
 *   │art │  Artist                 <- state
 *   └────┘  Hi-Res Lossless · FLAC · 4608 kbps · 24-bit · 96 kHz
 *           ▁▁▁▁▁▁ 1:04 / 3:47     <- from the timestamps
 *   [ Listen on YouTube Music ]    <- button 1
 *   [ Visit BitChord           ]   <- button 2
 * ```
 */
class DiscordRPC(
    val context: Context,
    token: String,
) : KizzyRPC(
    token = token,
    os = "Android",
    browser = "Discord Android",
    device = android.os.Build.DEVICE,
    userAgent = SuperProperties.userAgent,
    superPropertiesBase64 = SuperProperties.superPropertiesBase64,
) {
    /**
     * Pushes [song] to Discord as the current activity.
     *
     * [currentPlaybackTimeMillis] and [durationMillis] are turned into a
     * start/end timestamp pair rather than a progress value, because Discord
     * counts the bar down on its own clock from those two instants. So a
     * presence set once stays correct for the rest of the track, and the only
     * reason to send another is that something about the track *changed* —
     * which is also why [playbackSpeed] has to be divided out of both: at 1.5x
     * the wall-clock time left is not the media time left, and a presence that
     * ignored it would finish its countdown while the song was still playing.
     */
    suspend fun updateSong(
        song: Song,
        currentPlaybackTimeMillis: Long,
        durationMillis: Long,
        playbackSpeed: Float = 1.0f,
        useDetails: Boolean = false,
        status: String = "online",
        button1Text: String = "",
        button1Visible: Boolean = true,
        button2Text: String = "",
        button2Visible: Boolean = true,
        activityType: String = "listening",
        activityName: String = "",
        audioQuality: String? = null,
    ) = runCatching {
        val currentTime = System.currentTimeMillis()

        val adjustedPlaybackTime = (currentPlaybackTimeMillis / playbackSpeed).toLong()
        val calculatedStartTime = currentTime - adjustedPlaybackTime

        val songTitleWithRate = if (playbackSpeed != 1.0f) {
            "${song.title} [${String.format(Locale.ROOT, "%.2fx", playbackSpeed)}]"
        } else {
            song.title
        }

        val remainingDuration = durationMillis - currentPlaybackTimeMillis
        val adjustedRemainingDuration = (remainingDuration / playbackSpeed).toLong()

        // The old YouTube Music link button is gone: BitChord now plays the
        // listener's own OpenSubsonic library, which has no public watch URL.
        val buttonsList = mutableListOf<Pair<String, String>>()
        if (button2Visible) {
            val resolvedText = buttonLabel(button2Text, DEFAULT_BUTTON_2, song)
            buttonsList.add(resolvedText to PROJECT_URL)
        }

        val type = when (activityType) {
            "playing" -> Type.PLAYING
            "watching" -> Type.WATCHING
            "competing" -> Type.COMPETING
            else -> Type.LISTENING
        }

        val name = activityName.ifEmpty { appName() }

        val coverUrl = DiscordCoverArt.urlFor(song)
        com.music.bitchord.data.DebugLog.d(
            "DiscordCover",
            "song=${song.videoId} mbid=${song.albumMusicBrainzId} cover=$coverUrl",
        )
        setActivity(
            name = name,
            details = songTitleWithRate,
            state = song.artist,
            detailsUrl = null,
            // Asked for at a size Discord's own card actually draws — the row
            // thumbnail our lists use is 160px and reads soft blown up to the
            // 96dp sleeve in a presence card.
            //
            // Discord cannot authenticate against the private Subsonic server,
            // so it is only ever handed a public Cover Art Archive image keyed
            // by the album's MusicBrainz release id. Missing/failed covers fall
            // back to Discord drawing the BitChord application icon.
            largeImage = coverUrl?.let(RpcImage::ExternalImage),
            smallImage = null,
            // The card's optional third information line. Kept absent for
            // ordinary lossy streams so Discord only calls attention to a
            // measured premium format.
            largeText = audioQuality,
            smallText = null,
            buttons = if (buttonsList.isNotEmpty()) buttonsList else null,
            type = type,
            statusDisplayType = if (useDetails) StatusDisplayType.DETAILS else StatusDisplayType.STATE,
            since = currentTime,
            startTime = calculatedStartTime,
            endTime = currentTime + adjustedRemainingDuration,
            applicationId = DiscordApplication.ID,
            status = status,
        )
    }

    /**
     * The name Discord puts after "Listening to". Taken from the app's own
     * label so it tracks a rename, with the dev flavor's suffix dropped —
     * a side-by-side dev install should still look like bitchord to everyone
     * else on Discord.
     */
    private fun appName(): String =
        context.getString(R.string.app_name).removeSuffix(" Dev")

    companion object {
        const val PROJECT_URL = "https://github.com/kushagrasinghx/BitChord"

        const val DEFAULT_BUTTON_1 = ""
        const val DEFAULT_BUTTON_2 = "Visit BitChord"

        /** Discord draws the sleeve at roughly 96dp; 480px covers it on any density. */
        private const val ART_PX = 480

        /**
         * Resolves template variables in text.
         * Supported: {song_name}, {artist_name}, {album_name}
         */
        fun resolveVariables(text: String, song: Song): String {
            return text
                .replace("{song_name}", song.title)
                .replace("{artist_name}", song.artist)
                .replace("{album_name}", song.albumName ?: "")
        }

        /** Discord drops a whole activity whose button label isn't 1 to 32 characters. */
        const val BUTTON_LABEL_MAX = 32

        /**
         * A button's label with its variables filled in, kept to what Discord
         * accepts: cut to fit with an ellipsis, and [fallback] when it comes
         * out empty (an {album_name} for a single), so a long song name never
         * takes the whole card down (#1258).
         */
        fun buttonLabel(text: String, fallback: String, song: Song): String {
            val label = resolveVariables(text.ifEmpty { fallback }, song).trim()
            if (label.isEmpty()) return fallback
            if (label.codePointCount(0, label.length) <= BUTTON_LABEL_MAX) return label
            // By code point, so an emoji is never cut in half.
            val end = label.offsetByCodePoints(0, BUTTON_LABEL_MAX - 1)
            return label.substring(0, end).trimEnd() + "…"
        }
    }
}

/** Public Cover Art Archive lookup for Discord's external image proxy. */
internal object DiscordCoverArt {
    /** MBID -> final (redirect-resolved) public image URL, or "" when unavailable. */
    private val resolved = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun urlFor(song: Song): String? {
        val mbid = song.albumMusicBrainzId?.trim()?.takeIf { it.isNotBlank() } ?: return null
        resolved[mbid]?.let { return it.ifBlank { null } }
        val source = "https://coverartarchive.org/release/$mbid/front-500"
        val finalUrl = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val request = okhttp3.Request.Builder()
                        .url(source)
                        .header("Range", "bytes=0-0")
                        .build()
                    com.music.bitchord.data.Http.transportClient.newCall(request).execute().use { response ->
                        com.music.bitchord.data.DebugLog.d(
                            "DiscordCover",
                            "GET source=$source code=${response.code} final=${response.request.url}",
                        )
                        if (response.code == 200 || response.code == 206) {
                            // OkHttp already followed coverartarchive.org's
                            // redirect; hand Discord the final public image URL.
                            response.request.url.toString()
                        } else null
                    }
                }.onFailure {
                    com.music.bitchord.data.DebugLog.w(
                        "DiscordCover",
                        "GET source=$source failed: ${it::class.simpleName}: ${it.message}",
                    )
                }.getOrNull()
            }
        }.also {
            if (it == null) com.music.bitchord.data.DebugLog.w("DiscordCover", "GET source=$source timed out")
        }.orEmpty()
        resolved[mbid] = finalUrl
        com.music.bitchord.data.DebugLog.d("DiscordCover", "resolved $mbid -> $finalUrl")
        return finalUrl.ifBlank { null }
    }
}
