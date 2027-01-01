package com.music.bitchord.subsonic

import com.music.bitchord.data.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.Request
import java.io.IOException

class SubsonicException(
    message: String,
    val code: Int? = null,
    val httpStatus: Int? = null,
) : IOException(message)

/** Thin OpenSubsonic JSON client. Never logs credentials or request URLs. */
object SubsonicApi {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client by lazy {
        Http.transportClient.newBuilder()
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    suspend fun call(
        method: String,
        params: List<Pair<String, String>> = emptyList(),
        post: Boolean = false,
    ): JsonObject = withContext(Dispatchers.IO) {
        if (!SubsonicConfig.isConfigured) throw SubsonicException("No Subsonic server configured")
        val bases = SubsonicConfig.candidateBases()
        if (bases.isEmpty()) throw SubsonicException("No Subsonic server configured")
        var lastError: Throwable? = null
        for (base in bases) {
            try {
                val sub = callOnBase(base, method, params, post)
                SubsonicConfig.markActive(base)
                return@withContext sub
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: SubsonicException("Subsonic request failed")
    }

    private fun callOnBase(
        base: String,
        method: String,
        params: List<Pair<String, String>>,
        post: Boolean,
    ): JsonObject {
        val url = SubsonicConfig.url(method, params, base)
        val request = if (post) {
            // Form POST keeps long playlists out of the URL. The credentials
            // remain in the body as ordinary OpenSubsonic parameters.
            val form = FormBody.Builder()
            (params + SubsonicConfig.authParams()).forEach { (k, v) -> form.add(k, v) }
            Request.Builder().url(SubsonicConfig.restUrl(method, base)).post(form.build()).build()
        } else {
            Request.Builder().url(url).get().build()
        }
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw SubsonicException(
                    "Server returned HTTP ${response.code}",
                    httpStatus = response.code,
                )
            }
            val body = response.body?.string().orEmpty()
            val root = runCatching { json.parseToJsonElement(body) as? JsonObject }
                .getOrNull()
                ?: throw SubsonicException("Invalid response from server")
            val sub = root["subsonic-response"] as? JsonObject
                ?: throw SubsonicException("Missing subsonic-response")
            if (sub["status"].stringOrNull() == "failed") {
                val err = sub["error"] as? JsonObject
                throw SubsonicException(
                    err?.get("message").stringOrNull() ?: "Subsonic request failed",
                    err?.int("code"),
                )
            }
            sub
        }
    }

    suspend fun ping() = call("ping")

    suspend fun search3(
        query: String,
        artistCount: Int,
        artistOffset: Int,
        albumCount: Int,
        albumOffset: Int,
        songCount: Int,
        songOffset: Int,
    ): JsonObject = call(
        "search3",
        listOf(
            "query" to query,
            "artistCount" to artistCount.toString(),
            "artistOffset" to artistOffset.toString(),
            "albumCount" to albumCount.toString(),
            "albumOffset" to albumOffset.toString(),
            "songCount" to songCount.toString(),
            "songOffset" to songOffset.toString(),
        ),
    ).obj("searchResult3") ?: JsonObject(emptyMap())

    suspend fun getStarred2(): JsonObject =
        call("getStarred2").obj("starred2") ?: JsonObject(emptyMap())

    suspend fun getPlaylists(): List<JsonObject> =
        call("getPlaylists").obj("playlists")?.arr("playlist").orEmpty()

    suspend fun getPlaylist(id: String): JsonObject =
        call("getPlaylist", listOf("id" to id)).obj("playlist")
            ?: throw SubsonicException("Playlist not found")

    suspend fun getLyricsBySongId(id: String): JsonObject? =
        runCatching { call("getLyricsBySongId", listOf("id" to id)).obj("lyricsList") }.getOrNull()

    suspend fun getSong(id: String): JsonObject? =
        runCatching {
            val obj = call("getSong", listOf("id" to id))
            (obj["song"] as? JsonObject) ?: obj.arr("song").firstOrNull()
        }.getOrNull()

    suspend fun getArtistInfo2(id: String): JsonObject? =
        runCatching { call("getArtistInfo2", listOf("id" to id)).obj("artistInfo2") }.getOrNull()

    suspend fun getAlbumInfo2(id: String): JsonObject? =
        runCatching { call("getAlbumInfo2", listOf("id" to id)).obj("albumInfo") }.getOrNull()

    private fun starParam(id: String): Pair<String, String> = when {
        id.startsWith("al-") -> "albumId" to id
        id.startsWith("ar-") -> "artistId" to id
        else -> "id" to id
    }

    suspend fun star(id: String) {
        call("star", listOf(starParam(id)))
    }

    suspend fun unstar(id: String) {
        call("unstar", listOf(starParam(id)))
    }

    suspend fun scrobble(id: String, timeMillis: Long, submission: Boolean = true) {
        call(
            "scrobble",
            listOf(
                "id" to id,
                "time" to timeMillis.toString(),
                "submission" to submission.toString(),
            ),
        )
    }

    suspend fun createPlaylist(name: String, songIds: List<String>): String {
        val params = buildList {
            add("name" to name)
            songIds.forEach { add("songId" to it) }
        }
        val result = call("createPlaylist", params, post = songIds.size > 80)
        return result.obj("playlist")?.get("id").stringOrNull()
            ?: throw SubsonicException("Server did not return the new playlist")
    }

    suspend fun updatePlaylist(
        playlistId: String,
        name: String? = null,
        comment: String? = null,
        public: Boolean? = null,
        songIdsToAdd: List<String> = emptyList(),
        indexesToRemove: List<Int> = emptyList(),
    ) {
        val params = buildList {
            add("playlistId" to playlistId)
            if (name != null) add("name" to name)
            if (comment != null) add("comment" to comment)
            if (public != null) add("public" to public.toString())
            songIdsToAdd.forEach { add("songIdToAdd" to it) }
            indexesToRemove.forEach { add("songIndexToRemove" to it.toString()) }
        }
        call("updatePlaylist", params, post = params.size > 80)
    }

    suspend fun deletePlaylist(id: String) {
        call("deletePlaylist", listOf("id" to id))
    }

    suspend fun getOpenSubsonicExtensions(): List<String>? = try {
        call("getOpenSubsonicExtensions").arr("openSubsonicExtensions")
            .mapNotNull { it.get("name").stringOrNull() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    suspend fun getSonicSimilarTracks(id: String, count: Int): List<JsonObject> =
        call(
            "getSonicSimilarTracks",
            listOf("id" to id, "count" to count.toString()),
        ).arr("sonicMatch")
}

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
fun JsonObject.arr(key: String): List<JsonObject> =
    ((this[key] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { it as? JsonObject }

fun JsonObject.str(key: String): String? = this[key].stringOrNull()
fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

fun JsonElement?.stringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
