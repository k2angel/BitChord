# Replay / local statistics

## Local recording
- `ListeningRecorder` → `ListeningStats.record(song, playedMs, countsAsPlay)`.
- Minutes accumulate from sampler wall-clock time while audio plays; pauses reset the
  anchor without discarding the track's accumulated time.
- A play is counted once when the configured `playedThresholdPercent` (default 95%,
  range 20–100%) of the track has played, using the same shared calculation as Subsonic.
  At 100%, or when duration is unknown, the play is counted on natural track completion.
- `ListeningStats` stores monthly JSON files (tracks / artists / albums / hours / days).
- `recordAt(song, playedMs, plays, timestampMs)` allows importing multiple plays at past
  timestamps.
- `flushNow()` waits for pending monthly writes to complete.

## Importing Subsonic scrobble history
- `SubsonicReplayImport.kt`
  - Runs `syncFromSnapshot()` at startup and after a successful sync.
  - Reads `songs.playCount` / `songs.played` from the DB and tracks the imported count
    per song in SharedPreferences `bitchord_subsonic_replay` (key: `server|songId`).
  - Adds the difference `playCount - baseline` to the month of the `played` timestamp via
    `recordAt`.
  - On successful local scrobble submission (including a queued Subsonic listen delivered
    later by `ScrobbleRetry`), `onLocalScrobble(songId)` increments the baseline by 1 to
    prevent double counting on the next sync.
  - Pending Subsonic scrobbles are flushed before startup snapshot import and before a
    manual library sync, so the server snapshot and the baseline stay in step.
  - The baseline never decreases (the snapshot may be older than local scrobbles).
  - This is approximate because the server does not expose listen event history: it uses
    play count plus last played timestamp.

## Album artists
- Replay album rows use the release's album artist, not the track artist of whichever
  track was playing. `ListeningStats.albumArtistResolver` is registered at startup with
  `SubsonicDatabase.albumArtist(albumId)`, which reads the active snapshot's `albums.artist`.
- `ListeningStats.recordInternal` files new album plays under that credit.
- `ListeningStats.canonicalAlbumArtists` also applies the resolver when reading stored
  months, so history written before this fix (for example compilation tracks credited to
  individual artists) reads back under the album artist without deleting Replay data.
  Unresolvable albums (local files or rows without an album id) keep their recorded credit.

## Artist artwork
- `SubsonicArtwork.artistArtworkUrl(artistId)` builds `SubsonicConfig.coverUrl` from local
  DB `artists.coverArt`.
- Registered as `ListeningStats.artistArtworkResolver` at `AppSettings` startup.
- `ListeningStats.summary` uses `ArtistFacts.imageFor` → `artistArtworkResolver(entry.id)`
  → existing `entry.art` for artist rankings, fixing legacy Replay data that used album
  art as artist images.

## Related files
- `app/src/main/java/com/music/bitchord/data/stats/ListeningStats.kt`
- `app/src/main/java/com/music/bitchord/subsonic/SubsonicReplayImport.kt`
- `app/src/main/java/com/music/bitchord/subsonic/SubsonicArtwork.kt`
- `app/src/main/java/com/music/bitchord/playback/PlaybackService.kt` (scrobble / markPlayed)
