# Discord Rich Presence

## Files
- `app/src/main/java/com/music/bitchord/data/discord/DiscordRPC.kt`
- `shared/src/jvmSharedMain/kotlin/com/my/kizzy/rpc/ExternalAssets.kt`
- `shared/src/jvmSharedMain/kotlin/com/my/kizzy/rpc/RpcImage.kt`
- `app/src/main/java/com/music/bitchord/ui/screens/DiscordScreen.kt`

## Artwork flow
1. `Song.albumMusicBrainzId` is persisted in the local DB during sync and carried to the
   playing `Song` through `Song.toMediaItem` extras / `toSong` / `LastPlayed` /
   `BoundedContextPersistence`.
2. `DiscordCoverArt.urlFor(song)` performs a Range GET to
   `https://coverartarchive.org/release/{mbid}/front-500` and returns the final URL that
   OkHttp followed (`archive.org` / CDN).
   - Timeout is 8 seconds. The earlier 2.5-second timeout cut off redirect resolution and
     left the cover null.
   - Results are cached per MBID in memory (failures are cached as an empty string).
   - With no MBID or on failure, `largeImage = null` and Discord shows the BitChord icon.
3. `RpcImage.ExternalImage` registers the public URL with Discord's external-assets API
   and sets `mp:external/...` as the activity `large_image`.
4. Authenticated Subsonic cover URLs are never sent to Discord.

## Other Discord changes
- The YouTube Music link button (`button1`) is not sent; only Visit BitChord is.
- `ExternalAssets` / `DiscordCoverArt` contain debug-only `DebugLog` diagnostics; in
  release builds `DebugLog.sink` is unset so nothing is emitted.
- Core Discord RPC (Gateway connection, presence updates, app icon when no cover) is retained.
