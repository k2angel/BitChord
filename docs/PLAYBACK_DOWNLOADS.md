# Playback, downloads, and Cast

## Stream resolution
- `SubsonicConfig.streamUrlForNow(trackId)`:
  - Bit-perfect ON or quality LOSSLESS → `format=raw` (no server transcoding).
  - LOW → `maxBitRate=64`, MEDIUM → `192`, HIGH → `320`.
  - Uses the current `activeBaseUrl` (primary/fallback).
- `PlaybackService`'s `ResolvingDataSource` returns the Subsonic URL first when Subsonic
  is configured. It does not enter the YouTube resolution path.
- `MediaItem` keeps the existing `bitchord://watch?v=<trackId>` URI.
- `Played threshold` (`AppSettings.playedThresholdPercent`, default 95%, range 20–100%)
  decides when a track counts as played. Below 100%, reaching `duration × percent` of
  playback position marks it played; at 100% (or when duration is unknown), it is marked
  when the track ends naturally. Pauses do not advance the position, and a track change
  cancels an unmet threshold.
- Subsonic reports "now playing" when playback starts. Once the played threshold is
  reached, the listen is inserted into the SQLite `subsonic_pending_plays` queue and
  attempted with `scrobble(submission=true)`. A failed or unreachable submission stays
  pending and is retried on app start, network reconnect and by WorkManager; successful
  delivery removes the pending row and folds it into the local snapshot and
  `SubsonicReplayImport` baseline in one transaction.
- The pending rows are also the local play-count and last-played overlay: song/album
  play counts use `server playCount + pending count`, and recently played uses the
  latest pending start time. A permanent rejection simply drops the pending row, so the
  optimistic count and played timestamp revert automatically. Full library sync
  replaces the server snapshot and leaves pending rows untouched, so it need not be
  blocked while scrobbles are waiting.
- `AppSettings.offlineMode` is a displayed-library filter (downloaded albums/songs),
  not a scrobble gate: Now Playing and scrobble submission are attempted whenever an
  OpenSubsonic server is configured, and actual send failures are what queue the listen.
- In offline mode `prefetchAround` is disabled.

## Loudness normalization and ReplayGain
- `AppSettings.loudnessNormalization` is the master switch; `replayGainMode` selects
  Track (default) or Album gain.
- ReplayGain metadata comes from OpenSubsonic `getSong`/`search3` `replayGain` fields
  or from local file tags (ID3 `TXXX` / Vorbis comments). It takes precedence over the
  existing YouTube loudness figure; `fallbackGain` covers a missing mode gain and
  `baseGain` is added before conversion.
- Positive gain is limited to `1 / peak` when the matching peak is present; the
  `LoudnessProcessor` limiter remains the final safety net. The Audio Pipeline readout
  names the source and whether peak limiting applied.
- Downloads preserve the catalog ReplayGain fields in `SavedSongMetadata`.

## Downloads
- `Downloads.routeFor`: when Subsonic is configured, uses
  `SubsonicConfig.streamUrlForDownload`.
  - STANDARD=128 kbps, HIGH=320 kbps, LOSSLESS=raw.
  - `Downloader.probe` detects the container; `fetchDirect` downloads directly.
- Downloads are stored only in the app-private persistent storage
  (`filesDir/downloads`); the Music-folder export toggle has been removed.
- Files are named from the track id plus extension (`<videoId>.<ext>`), not from the
  title or artist. Display metadata stays in `SavedSongMetadata`.
- Downloading stores the audio bytes as received: no separate cover download, metadata
  rewriting, embedded lyrics or artwork sidecar is performed. Artwork is served through
  the app's normal Coil image cache.
- Downloaded songs are recorded in `Downloads.saved` / `Downloads.collections` and used
  for offline mode and local URI detection during playback. `SavedCollection` stores
  only the release `id` and its `videoIds`; titles, subtitles, covers and album/playlist
  kinds are resolved from the local OpenSubsonic snapshot when displayed, with saved
  track metadata as the fallback. Downloaded releases open their normal album/playlist
  page rather than a separate `local:playlist:` page.

## Cast
- `PlaybackService.resolveForCast` obtains the Subsonic URL through the resolver.
- `Song.streamContentType` is stored in `MediaItem` extras and used as the Cast MIME type;
  if unknown, it is inferred from the URL.
- Cover images are not passed to Cast; the app uses the authenticated URL internally.

## Retained features
- Equalizer / crossfade / Automix / karaoke / bit-perfect / local file playback /
  Downloads / Cached songs retain the existing implementation.
