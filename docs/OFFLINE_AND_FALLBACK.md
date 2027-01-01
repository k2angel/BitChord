# Offline mode, fallback server, and fallback covers

## Server URL failover
- `SubsonicConfig.baseUrl`: primary (e.g. LAN IP)
- `SubsonicConfig.fallbackBaseUrl`: secondary (e.g. Tailscale IP)
- `SubsonicConfig.activeBaseUrl`: currently used URL
- `AppSettings.watchConnection()` inspects all network capabilities; when a Wi-Fi transport
  exists it prefers the primary URL, otherwise the fallback. It uses
  `ConnectivityManager.allNetworks` so Wi-Fi presence is detected correctly even while a
  VPN is connected.
- `SubsonicApi.call` tries `candidateBases()` (active → primary → fallback) in order and
  marks the successful base active. Connect timeout is 5 seconds.
- Cover and stream URLs use `activeBaseUrlNow`.

## Offline mode
Three independent toggles in the main settings:
- `offlineModeManual` (manual offline)
- `offlineWhenWifiDisconnected` (auto offline when Wi-Fi is disconnected)
- `offlineWhenVpnConnected` (auto offline when VPN is connected)

`AppSettings.offlineMode` is the OR of these. It controls which library views are shown
(downloaded albums/songs) and disables read-ahead prefetching; scrobble submission is
governed by the configured server and actual delivery result, not by this filter.
Pending scrobbles in SQLite also supply the local play-count/played overlay used by the
snapshot views, independently of offline mode.

### Filtering
`SubsonicBackendImpl` consults `AppSettings.offlineMode` and limits the following to
downloaded content:
- `Downloads.saved.value.keys` = downloaded song IDs
- non-playlist collections in `Downloads.collections` containing at least one saved song
  = downloaded album IDs
- Home: downloaded album / song shelves
- Library: downloaded albums + "Downloaded songs" card (`offline:songs`)
- Search: downloaded songs and albums only
- Explore: Downloaded / Genres (genres of downloaded songs)
- Radio: generated from the downloaded song pool; if `getSonicSimilarTracks` is
  available, its results are filtered to downloaded song IDs first, then the
  downloaded-pool generation fills any remaining slots
- History / Recents / album detail / artist detail / label detail are also limited to saved items
- Offline disables `PlaybackService.prefetchAround` and skips scrobble network submission
- `MainViewModel` observes changes to `AppSettings.offlineMode` and reloads
  Home / Library / Playlists / Explore / Mixes

## Image cache persistence
- Artwork uses Coil's disk cache, configured in `BitChordApplication`.
- `persistentImageCache` defaults to **off**:
  - off: `cacheDir/image_cache` with its 100 MB cap, subject to Android cache cleanup
    and cleared on app version updates;
  - on: `noBackupFilesDir/image_cache` with no app-side size limit, preserved across
    Android cache cleanup and app updates (excluded from Auto Backup/device transfer
    like the audio cache).
- Toggling moves the existing cache directory and rebuilds the Coil image loader so the
  change applies immediately. Settings → Clear image cache still clears it in either mode.

## Fallback covers
In `ShelfCard` (Home/Library) and `MixesScreen` cards, when the cover URL is empty or
loading fails:
- Category-specific gradient + icon:
  - `al-` / `MPRE`: album
  - `ar-` / `UC` / `label:`: artist
  - `pl-` / `VL` / `PL`: playlist
  - `genre:` / `subsonic:` / `offline:`: genre/other
  - `videoId` present: song
- Implementation: internal `FallbackShelfCover` in
  `sharedUi/.../screens/HomeScreen.kt`.
- The Liked Music card in Library has its own red-to-purple gradient + heart icon.
- Album/artist detail covers use the existing `CoverPlaceholder` fallback.
