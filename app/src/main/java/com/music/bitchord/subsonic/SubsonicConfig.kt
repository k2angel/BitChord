package com.music.bitchord.subsonic

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.auth.AuthStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

enum class SubsonicAuthMode { API_KEY, PASSWORD }

/**
 * The single configured OpenSubsonic server.
 *
 * The address and username live in ordinary preferences (they are needed
 * before decryption and are not secrets); the API key or password lives only
 * in [AuthStore]'s encrypted storage and never enters the metadata database.
 */
object SubsonicConfig {
    private const val PREFS = "bitchord_subsonic"
    private const val KEY_SERVER = "server"
    private const val KEY_FALLBACK_SERVER = "fallback_server"
    private const val KEY_USER = "username"
    private const val KEY_MODE = "auth_mode"
    private const val SECRET_API_KEY = "subsonic_api_key"
    private const val SECRET_PASSWORD = "subsonic_password"
    private const val API_VERSION = "1.16.1"
    private const val CLIENT_NAME = "BitChord"

    private lateinit var prefs: SharedPreferences
    private lateinit var auth: AuthStore
    private val random = SecureRandom()

    private val _configured = MutableStateFlow(false)
    val configured: StateFlow<Boolean> = _configured.asStateFlow()

    private val _serverUrl = MutableStateFlow("")
    val serverUrl: StateFlow<String> = _serverUrl.asStateFlow()

    private val _fallbackServerUrl = MutableStateFlow("")
    val fallbackServerUrl: StateFlow<String> = _fallbackServerUrl.asStateFlow()

    private val _activeBaseUrl = MutableStateFlow("")
    val activeBaseUrl: StateFlow<String> = _activeBaseUrl.asStateFlow()

    fun init(context: Context, authStore: AuthStore) {
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        auth = authStore
        _serverUrl.value = prefs.getString(KEY_SERVER, "").orEmpty()
        _fallbackServerUrl.value = prefs.getString(KEY_FALLBACK_SERVER, "").orEmpty()
        _activeBaseUrl.value = _serverUrl.value
        _configured.value = isConfiguredNow()
    }

    fun save(
        serverUrl: String,
        username: String,
        mode: SubsonicAuthMode,
        secret: String,
        fallbackServerUrl: String = "",
    ) {
        val previousAccount = com.music.bitchord.data.scrobbling.ScrobbleRetry.subsonicAccount()
        val base = normalizeServerUrl(serverUrl)
        val fallback = normalizeServerUrl(fallbackServerUrl)
        prefs.edit()
            .putString(KEY_SERVER, base)
            .putString(KEY_FALLBACK_SERVER, fallback)
            .putString(KEY_USER, username.trim())
            .putString(KEY_MODE, mode.name)
            .apply()
        _fallbackServerUrl.value = fallback
        _activeBaseUrl.value = if (fallback.isNotBlank() &&
            !com.music.bitchord.data.settings.AppSettings.wifiConnected.value
        ) fallback else base
        when (mode) {
            SubsonicAuthMode.API_KEY -> {
                auth.setSettingSecret(SECRET_API_KEY, secret.trim())
                auth.setSettingSecret(SECRET_PASSWORD, null)
            }
            SubsonicAuthMode.PASSWORD -> {
                auth.setSettingSecret(SECRET_PASSWORD, secret)
                auth.setSettingSecret(SECRET_API_KEY, null)
            }
        }
        _serverUrl.value = base
        _configured.value = isConfiguredNow()
        val nextAccount = com.music.bitchord.data.scrobbling.ScrobbleRetry.subsonicAccount()
        if (previousAccount.isNotEmpty() && previousAccount != nextAccount) {
            com.music.bitchord.data.scrobbling.ScrobbleRetry.clearSubsonic()
        }
    }

    fun clear() {
        prefs.edit().clear().apply()
        auth.setSettingSecret(SECRET_API_KEY, null)
        auth.setSettingSecret(SECRET_PASSWORD, null)
        _serverUrl.value = ""
        _fallbackServerUrl.value = ""
        _activeBaseUrl.value = ""
        _configured.value = false
        com.music.bitchord.data.scrobbling.ScrobbleRetry.clearSubsonic()
    }

    val baseUrl: String get() = if (::prefs.isInitialized) prefs.getString(KEY_SERVER, "").orEmpty() else ""
    val fallbackBaseUrl: String
        get() = if (::prefs.isInitialized) prefs.getString(KEY_FALLBACK_SERVER, "").orEmpty() else ""
    val activeBaseUrlNow: String
        get() = _activeBaseUrl.value.takeIf { it.isNotBlank() } ?: baseUrl

    fun candidateBases(): List<String> {
        val active = _activeBaseUrl.value
        return listOf(active, baseUrl, fallbackBaseUrl)
            .map { it.trim().trimEnd('/') }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun markActive(base: String) {
        val normalized = base.trim().trimEnd('/')
        if (normalized.isNotEmpty() && _activeBaseUrl.value != normalized) {
            _activeBaseUrl.value = normalized
        }
    }

    fun onConnectivityChanged(wifiConnected: Boolean) {
        if (!isConfiguredNow()) return
        val preferred = if (wifiConnected || fallbackBaseUrl.isBlank()) baseUrl else fallbackBaseUrl
        _activeBaseUrl.value = preferred
    }
    val username: String get() = if (::prefs.isInitialized) prefs.getString(KEY_USER, "").orEmpty() else ""
    val mode: SubsonicAuthMode
        get() = if (!::prefs.isInitialized) SubsonicAuthMode.API_KEY else runCatching {
            SubsonicAuthMode.valueOf(prefs.getString(KEY_MODE, null) ?: SubsonicAuthMode.API_KEY.name)
        }.getOrDefault(SubsonicAuthMode.API_KEY)

    val secret: String
        get() = if (!::auth.isInitialized) "" else when (mode) {
            SubsonicAuthMode.API_KEY -> auth.settingSecret(SECRET_API_KEY).orEmpty()
            SubsonicAuthMode.PASSWORD -> auth.settingSecret(SECRET_PASSWORD).orEmpty()
        }

    fun isConfiguredNow(): Boolean {
        if (!::prefs.isInitialized || !::auth.isInitialized) return false
        return baseUrl.isNotBlank() && when (mode) {
            SubsonicAuthMode.API_KEY -> secret.isNotBlank()
            SubsonicAuthMode.PASSWORD -> username.isNotBlank() && secret.isNotBlank()
        }
    }

    val isConfigured: Boolean get() = isConfiguredNow()

    /** Stable identity of the configured server, used for the settings row. */
    val serverHost: String
        get() = runCatching { baseUrl.toHttpUrlOrNull()?.host }.getOrNull().orEmpty()

    /** The REST endpoint for [method] (without `.view`). */
    fun restUrl(method: String, base: String = activeBaseUrlNow): String =
        "${base.trimEnd('/')}/rest/$method.view"

    /** Auth/format parameters appended to every API call. */
    fun authParams(): List<Pair<String, String>> {
        val common = listOf(
            "v" to API_VERSION,
            "c" to CLIENT_NAME,
            "f" to "json",
        )
        return when (mode) {
            SubsonicAuthMode.API_KEY -> listOf("apiKey" to secret) + common
            SubsonicAuthMode.PASSWORD -> {
                val salt = randomSalt()
                val token = md5(secret + salt)
                listOf(
                    "u" to username,
                    "t" to token,
                    "s" to salt,
                ) + common
            }
        }
    }

    fun url(
        method: String,
        params: List<Pair<String, String>> = emptyList(),
        base: String = activeBaseUrlNow,
    ): String {
        val query = (params + authParams()).joinToString("&") { (k, v) ->
            "${encode(k)}=${encode(v)}"
        }
        return "${restUrl(method, base)}?$query"
    }

    /** Full-size cover art URL with the credentials needed to fetch it. */
    fun coverUrl(coverArtId: String?): String? {
        if (coverArtId.isNullOrBlank() || !isConfigured) return null
        // No size parameter: OpenSubsonic returns the original/full-size art.
        return url("getCoverArt", listOf("id" to coverArtId))
    }

    /**
     * A playback or download stream URL.
     *
     * Original quality is `format=raw` (no server-side transcoding); a capped
     * request asks the server for at most [maxBitRate] kbps.
     */
    fun streamUrl(trackId: String, original: Boolean, maxBitRate: Int? = null): String =
        url(
            "stream",
            buildList {
                add("id" to trackId)
                if (original || maxBitRate == null || maxBitRate >= Int.MAX_VALUE) {
                    add("format" to "raw")
                } else {
                    add("maxBitRate" to maxBitRate.toString())
                }
            },
        )

    /**
     * The stream URL for playback right now: bit-perfect and original-quality
     * ceilings ask for `format=raw`; lower ceilings pass `maxBitRate`.
     */
    fun streamUrlForNow(trackId: String): String {
        val ceiling = com.music.bitchord.data.settings.AppSettings.effectiveAudioQuality
        val bitPerfect = com.music.bitchord.data.settings.AppSettings.bitPerfectMode.value !=
            com.music.bitchord.data.settings.BitPerfectMode.OFF
        val original = bitPerfect ||
            ceiling == com.music.bitchord.data.settings.AudioQuality.LOSSLESS
        val cappedKbps = when (ceiling) {
            com.music.bitchord.data.settings.AudioQuality.LOW -> 64
            com.music.bitchord.data.settings.AudioQuality.MEDIUM -> 192
            com.music.bitchord.data.settings.AudioQuality.HIGH -> 320
            com.music.bitchord.data.settings.AudioQuality.LOSSLESS -> null
        }
        return streamUrl(trackId, original, if (original) null else cappedKbps)
    }

    fun streamUrlForDownload(
        trackId: String,
        quality: com.music.bitchord.data.settings.DownloadQuality,
    ): String {
        val cappedKbps = when (quality) {
            com.music.bitchord.data.settings.DownloadQuality.STANDARD -> 128
            com.music.bitchord.data.settings.DownloadQuality.HIGH -> 320
            com.music.bitchord.data.settings.DownloadQuality.LOSSLESS -> null
        }
        return streamUrl(trackId, original = cappedKbps == null, maxBitRate = cappedKbps)
    }

    /** Whether plain HTTP may be sent to [url]: only the configured server origin. */
    fun cleartextAllowed(url: String): Boolean {
        if (!isConfigured) return false
        val target = runCatching { url.trim().toHttpUrlOrNull() }.getOrNull() ?: return false
        return listOf(baseUrl, fallbackBaseUrl).any { base ->
            val server = runCatching { base.trimEnd('/').toHttpUrlOrNull() }.getOrNull() ?: return@any false
            target.scheme == server.scheme &&
                target.host == server.host &&
                target.port == server.port
        }
    }

    fun normalizeServerUrl(input: String): String {
        var value = input.trim().trimEnd('/')
        if (value.isEmpty()) return ""
        if (!value.startsWith("http://", ignoreCase = true) &&
            !value.startsWith("https://", ignoreCase = true)
        ) {
            value = "https://$value"
        }
        // Accept a pasted .../rest endpoint as the server root.
        val restIndex = value.indexOf("/rest/", ignoreCase = true)
        if (restIndex > 0) value = value.substring(0, restIndex)
        if (value.endsWith("/rest", ignoreCase = true)) value = value.dropLast(5)
        return value.trimEnd('/')
    }

    fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun randomSalt(): String {
        val bytes = ByteArray(12)
        random.nextBytes(bytes)
        return bytes.joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    }

    fun md5(value: String): String =
        MessageDigest.getInstance("MD5")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { String.format(Locale.ROOT, "%02x", it) }
}
