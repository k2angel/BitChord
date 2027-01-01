# OpenSubsonic backend

## Purpose
BitChord's catalog, search, playback, library, and playlists are backed by a local
snapshot of a single OpenSubsonic server (primarily LMS / epoupon-lms). YouTube
Music / Innertube is not used as a catalog.

## Main files
- `app/src/main/java/com/music/bitchord/subsonic/SubsonicConfig.kt`
  - Stores server URL, fallback URL, username, auth mode, and the API key/password.
  - Password auth sends `u/t/s` + MD5(password + salt); API-key auth sends `apiKey`.
  - Secrets are stored in `AuthStore` (EncryptedPrefs) and never written to the DB,
    logs, or commits.
  - Tracks `activeBaseUrl`; prefers the primary URL on Wi-Fi and the fallback URL otherwise.
  - `streamUrlForNow` / `streamUrlForDownload` generate `format=raw` / `maxBitRate`.
  - `cleartextAllowed` permits plain HTTP only for the configured primary/fallback origins.
- `app/src/main/java/com/music/bitchord/subsonic/SubsonicApi.kt`
  - JSON REST client. Fails over to the fallback URL when the primary fails and records
    the successful base via `SubsonicConfig.markActive`.
  - Connect timeout is 5 seconds so failover is not delayed.
  - Implemented endpoints: `ping`, `search3`, `getStarred2`, `getPlaylists`, `getPlaylist`,
    `createPlaylist`, `updatePlaylist`, `deletePlaylist`, `star`/`unstar`, `scrobble`,
    `getSong`, `getArtistInfo2`, `getAlbumInfo2`, `getLyricsBySongId`.
    `getCoverArt` is requested without a `size` parameter so the server returns
    the original/full-size artwork; Coil downsamples it for each display size.
  - `star`/`unstar` selects `id` / `albumId` / `artistId` based on the ID prefix.
- `app/src/main/java/com/music/bitchord/subsonic/SubsonicDatabase.kt`
  - SQLite snapshot. Tables: `meta`, `songs`, `albums`, `artists`, `playlists`,
    `playlist_songs`. Every row carries a `generation`; sync writes into a staging
    generation. `meta.active_generation` and `meta.server` track the active generation
    and target server.
  - Schema version is 7. v1→v2: album `releaseDate` / `label` / `releaseTypes` and
    artist `biography`. v3: album `playCount`. v4: songs `comment`. v5:
    `songs.artistCredits` and `albums.artistCredits` (JSON encoded OpenSubsonic
    `artists` arrays). v6: truncates existing song comments to 1000 chars,
    because some LMS rows carry megabyte scanner/APIC dumps in `comment` that
    overflow SQLite CursorWindow on whole-table reads. v7: `artists.similarArtists`
    from `getArtistInfo2.similarArtist`. All upgrades preserve the existing
    snapshot.
  - `readableGeneration()` returns 0 if the configured server does not match the
    snapshot's server.
- `app/src/main/java/com/music/bitchord/subsonic/SubsonicSync.kt`
  - Manual sync. Full scan of `search3` with an empty query in 1000-item pages for
    artists, albums, and songs.
  - Albums: `releaseDate`, `originalReleaseDate`, `recordLabels`, `releaseTypes`,
    `playCount`, and the `artists` array (stored as `artistCredits`); missing
    MBIDs are filled via `getAlbumInfo2`.
  - Artists: `biography` / MBID / `similarArtists` (the `similarArtist`
    array) via `getArtistInfo2`.
  - Songs: main fields from `search3`; only rows with empty artist / duration /
    contentType are filled via `getSong`; `comment` (capped at 1000 chars) and
    the `artists` array (`artistCredits`) are also saved.
  - Playlists: `getPlaylists` → `getPlaylist` with entries.
  - Only on success does `commitGeneration` switch generations and delete the old one;
    failure or cancellation discards the staging data.
  - Progress is exposed in `SubsonicSync.progress` (running / stage / current / detail /
    error / `lastSuccessAt`).
  - Sync runs in an internal IO scope, so it continues when leaving the screen;
    `cancel()` aborts it.
- `app/src/main/java/com/music/bitchord/subsonic/SubsonicBackendImpl.kt`
  - Implementation of `SubsonicBackend`. Serves Home / Explore / Search / Radio / Library /
    Detail and playlist writes from local SQLite.
  - Receives the application `Context` for standard discography/search subtitle
    formatting (localized release type and year) and supplies album detail
    headers in `artist • localized release type • localized year` format for
    BitChord's standard `headerLines` rendering.
    Artist/label discographies and album download/genre lists sort by release
    date descending (year fallback) then album title descending; Library album
    shelves and grids keep their fixed alphabetical default order (with
    `RELEASE_DATE` as an explicit option). The Subsonic login name is not used
    as the player's personal-phone label (`This phone` is shown).
  - `SubsonicBackend.isConfigured` is always true (returns empty data with generation=0
    when unconfigured, preventing fallback to YouTube).
  - `downloadedCollectionInfo(ids)` resolves saved download record ids against
    the local snapshot: albums reuse `releaseListSubtitle()` for cards and
    `detailHeaderSubtitle()` for pages; playlists use their snapshot row and
    playlist entries; `VLLM` resolves as Liked Music.
  - Download records store only `id` and `videoIds`. `MainViewModel` refreshes
    the resolved metadata map on collection/saved/local-playlist changes and
    after a successful sync; missing snapshot entries fall back to downloaded
    track metadata in the app layer.
  - Playlist `setVideoId` uses a `position:songId` token. On delete it compares against
    the latest server entries and converts to LMS `updatePlaylist(songIndexToRemove)`.
    Reordering is delete-all + re-add.
  - Offline filtering to downloaded content also happens here.
- `shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/SubsonicBackend.kt`
  - Interface and `SubsonicBackendHost` used by the shared layer to call the app-layer backend.
- `shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/YtMusicRepository.kt`
  - Delegation layer preserving existing call sites. When the backend is present, all
    catalog methods delegate to Subsonic.

## Settings and onboarding
- `OnboardingScreen.kt`: first-run setup for server URL, optional fallback URL, username,
  API key/password, connection test, and manual sync (progress/cancel). `onboardingComplete`
  is set only after a successful sync.
- `SubsonicServerScreen.kt`: Settings → Server settings. Saves URL, fallback URL, and
  credentials, and tests the connection only. Sync is not here; it lives on the
  Server & sync screen.
- `AccountAndScrobblingScreen.kt`: server info, manual sync, relative sync time
  (`sync_seconds_ago` under 60 s, `sync_minutes_ago` under 1 h,
  `sync_hours_minutes_ago` beyond that; ticks while the screen is open),
  Discord, disconnect.
- The Person icon at the top right of Settings opens the original settings screen
  (category list).

## Cleartext HTTP policy
- `AndroidManifest.xml` sets `usesCleartextTraffic="true"`.
- `data/sources/CleartextPolicy.kt` `cleartextPermitted` allows only
  `SubsonicConfig.cleartextAllowed`.
- `shared/.../Http.kt` has `cleartextGuard`; Android sets `SubsonicConfig.cleartextAllowed`
  at startup. OkHttp rejects `http://` requests to any origin other than the configured ones.

## Album play counts
- `albums_effective.playCount` matches LMS `Listen::getCount(user, release)`:
  the minimum effective `playCount` among the album's tracks in `songs_effective`
  (so each full-album listen advances it by one), or 0 when there are no tracks.
- Pending local scrobbles are included through `songs_effective`; the server's
  `albums.playCount` is not used directly.
- The Library "On Device" album list reuses the Library Albums shelf card
  metadata (including this effective play count) by browse id, so downloaded
  album cards sort with the same album orders without adding catalog fields to
  download records.

## AutoPlay and sonic similarity
- `SubsonicSonic` checks the OpenSubsonic `sonicSimilarity` extension advertised by
  `getOpenSubsonicExtensions`. The result is cached per configured server; a failed
  probe is not cached so it can be retried.
- When supported, `SubsonicBackendImpl.radio()` calls `getSonicSimilarTracks` with
  the seed track ID and requests 50 matches. The `sonicMatch[].entry` songs are kept
  in the server's similarity order and come before the existing local fallback.
- If the server is unsupported, has no analysis/results, or the call fails, the
  existing genre/artist/random local radio is used. Sonic and local candidates are
  de-duplicated, with the seed first.
- In offline mode, sonic matches are still filtered to downloaded song IDs, and the
  fallback radio remains generated from the downloaded pool.
- AutoPlay, explicit song/station starts, and playlist suggestions all share the
  `YtMusicRepository.radio()` path, so Sonic takes priority wherever supported.
- The network request runs outside the snapshot DB transaction; malformed
  `sonicMatch` entries are skipped without failing the radio.

## ReplayGain
- `SubsonicSync.parseSongRow()` reads the OpenSubsonic `replayGain` object
  (`trackGain`, `albumGain`, `trackPeak`, `albumPeak`, `baseGain`, `fallbackGain`).
- Snapshot schema v9 stores the values on `songs` / `songs_effective`; existing
  snapshots are preserved and filled on the next sync.
- `Song.replayGain` is carried through MediaItem extras, LastPlayed, bounded-context
  persistence and downloaded-song metadata.
- Playback applies track or album gain (`AppSettings.replayGainMode`, default Track),
  falls back to `fallbackGain` when that mode is missing, adds `baseGain`, converts
  dB to linear gain, and caps positive gain with the matching peak (`1 / peak`).
  Existing YouTube loudness normalization remains the fallback when no ReplayGain
  metadata is available. Local files can supply tags through Media3's parsed metadata
  (`TXXX` / Vorbis comments).

## Known limitations
- OpenSubsonic playlist handling aligns with LMS's flat index-based API.
- Offline search and lists intersect the local snapshot with download records.
