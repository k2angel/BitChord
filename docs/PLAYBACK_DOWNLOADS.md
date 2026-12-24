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
- Downloaded songs are recorded in `Downloads.saved` / `Downloads.collections` and used
  for offline mode and local URI detection during playback.

## Cast
- `PlaybackService.resolveForCast` obtains the Subsonic URL through the resolver.
- `Song.streamContentType` is stored in `MediaItem` extras and used as the Cast MIME type;
  if unknown, it is inferred from the URL.
- Cover images are not passed to Cast; the app uses the authenticated URL internally.

## Retained features
- Equalizer / crossfade / Automix / karaoke / bit-perfect / local file playback /
  Downloads / Cached songs retain the existing implementation.
