# Playback, downloads, and Cast

## Stream resolution
- `SubsonicConfig.streamUrlForNow(trackId)`:
  - Bit-perfect ON or quality LOSSLESS → `format=raw` (no server transcoding).
  - LOW → `maxBitRate=64`, MEDIUM → `192`, HIGH → `320`.
  - Uses the current `activeBaseUrl` (primary/fallback).
- `PlaybackService`'s `ResolvingDataSource` returns the Subsonic URL first when Subsonic
  is configured. It does not enter the YouTube resolution path.
- `MediaItem` keeps the existing `bitchord://watch?v=<trackId>` URI;
  `SubsonicSync.markPlayed` updates the local DB `played` column.
- In offline mode `prefetchAround` is disabled and scrobble network submission is skipped.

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
