# Discord Rich Presence

## Files
- `app/src/main/java/com/music/bitchord/data/discord/DiscordRPC.kt`
- `app/src/main/java/com/music/bitchord/data/discord/DiscordPresencePublisher.kt`
- `shared/src/jvmSharedMain/kotlin/com/my/kizzy/rpc/ExternalAssets.kt`
- `shared/src/jvmSharedMain/kotlin/com/my/kizzy/rpc/RpcImage.kt`
- `app/src/main/java/com/music/bitchord/ui/screens/DiscordScreen.kt`

## Artwork flow
1. `Song.albumMusicBrainzId` is persisted in the local DB during sync and carried to the
   playing `Song` through `Song.toMediaItem` extras / `toSong` / `LastPlayed` /
   `BoundedContextPersistence`.
2. `PlaybackService.pushDiscordPresence()` builds a `DiscordPresence` and publishes it
   immediately. The initial activity has `coverUrl = null` unless both the Cover Art
   Archive URL and Discord's external-asset path are already cached, so presence is
   never blocked on network artwork work.
3. In parallel, `DiscordCoverArt.urlFor(song)` performs a Range GET to
   `https://coverartarchive.org/release/{mbid}/front-500` and resolves the final URL
   that OkHttp followed (`archive.org` / CDN).
   - Timeout is 8 seconds, cached per MBID in memory (failures are cached as an empty
     string).
   - With no MBID or on failure, the activity remains up without artwork and Discord
     shows the BitChord icon.
4. When the URL is ready and the same track/presence generation is still playing,
   `PlaybackService` copies the latest `DiscordPresence` with `coverUrl` set and
   publishes it again. The original text/timestamps/buttons are preserved, so only the
   artwork changes.
5. `PlaybackService` pre-registers the resolved URL with Discord's external-assets API
   (`DiscordRPC.prepareCoverArt`) before publishing the image-bearing update, so the
   second `setActivity` finds the `mp:external/...` path already cached. The original
   activity remains visible throughout that network work, and later updates (same
   album/settings changes) attach it immediately.
6. `DiscordPresencePublisher` serializes all presence/clear writes and keeps only the
   latest pending update (latest-wins), so delayed artwork or settings changes cannot
   overwrite a newer track.
7. Authenticated Subsonic cover URLs are never sent to Discord.

## Other Discord changes
- The YouTube Music link button (`button1`) is not sent; only Visit BitChord is.
- `ExternalAssets` / `DiscordCoverArt` contain debug-only `DebugLog` diagnostics; in
  release builds `DebugLog.sink` is unset so nothing is emitted.
- Core Discord RPC (Gateway connection, presence updates, app icon when no cover) is retained.
