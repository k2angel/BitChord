package com.music.bitchord.subsonic

import coil3.intercept.Interceptor
import coil3.request.ImageResult
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Gives Subsonic cover requests a stable Coil cache key.
 *
 * The live URL carries a fresh password-auth salt on every call and can point
 * at either the primary or fallback server, so the URL itself is not a usable
 * cache identity. Keying by the configured primary server, username and
 * cover-art id lets cached artwork survive regenerated URLs and unreachable
 * servers while still separating different accounts and servers. The request
 * data is left untouched, so online fetches keep using the current
 * authenticated URL and server fallback.
 */
class SubsonicCoverCacheKey : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val key =
            subsonicCoverCacheKey(
                url = request.data as? String,
                serverUrl = SubsonicConfig.baseUrl,
                username = SubsonicConfig.username,
            ) ?: return chain.proceed()
        val keyedRequest =
            request.newBuilder()
                .diskCacheKey(key)
                .memoryCacheKey(key)
                .build()
        return chain.withRequest(keyedRequest).proceed()
    }
}

/**
 * The canonical cache key for a Subsonic `getCoverArt` URL, or null for every
 * other image. Pure so the identity rules stay unit-testable.
 */
internal fun subsonicCoverCacheKey(
    url: String?,
    serverUrl: String,
    username: String,
): String? {
    if (url.isNullOrBlank()) return null
    val parsed = url.toHttpUrlOrNull() ?: return null
    val path = parsed.encodedPath.trimEnd('/')
    if (!path.endsWith("/rest/getCoverArt.view") && !path.endsWith("/rest/getCoverArt")) {
        return null
    }
    val coverArtId = parsed.queryParameter("id")?.takeIf { it.isNotBlank() } ?: return null
    val server = serverUrl.trim().trimEnd('/')
    if (server.isEmpty()) return null
    return listOf("subsonic-cover", server, username.trim(), coverArtId)
        .joinToString("\u0000")
}
