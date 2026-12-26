# BitChord — OpenSubsonic / epoupon.lms fork

A personal fork of [BitChord](https://github.com/TeamBitChord/BitChord) that turns the Android app into an OpenSubsonic music player for an [epoupon/lms](https://github.com/epoupon/lms) server.

<p align="center">
  <img src="Logo.png" alt="BitChord app icon" width="160" />
</p>

<p align="center">
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.k2angel.bitchord%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fk2angel%2FBitChord%22%2C%22author%22%3A%22k2angel%22%2C%22name%22%3A%22BitChord%22%7D">
    <img src="Obtainium.png" alt="Get it on Obtainium" height="56" />
  </a>
</p>

The Obtainium button adds this repository (`k2angel/BitChord`) as an app source. APKs are published on the [Releases](https://github.com/k2angel/BitChord/releases) page, which is also where this fork checks for in-app updates.

## Important notice

- **Personal fork.** This repository is my private/personal fork of BitChord. It is not an official upstream BitChord release, and I do not provide general support or guarantees for other people's servers or devices.
- **Only tested and supported with epoupon/lms.** The only server this fork has been built and tested against is a single **epoupon/lms** server exposed through **OpenSubsonic**. Other OpenSubsonic servers may work, but they are untested and unsupported.
- **Vibe coded.** Most of the changes here were written with heavy AI/coding-agent assistance — "vibe coding" — against my own library and device. The code builds and the app works for my use case, but expect rough edges, and do not treat this as production-grade software.
- **Not affiliated with epoupon/lms, BitChord upstream, or YouTube/Google.** Use at your own risk and make sure your setup complies with the licenses and terms that apply to you.

## What this fork adds and changes

The app keeps BitChord's UI, player, local playback, downloads, Cast, lyrics, Discord Rich Presence and Replay features, while replacing the catalog with a local OpenSubsonic snapshot.

### OpenSubsonic backend

- Single OpenSubsonic server configured with username plus either **API key** or **password** authentication.
- Credentials are stored in encrypted preferences (`AuthStore`), never in the SQLite database, logs, or Replay data.
- Full manual library sync into a local SQLite snapshot:
  - artists, albums, songs, playlists, credits, release metadata, favourites and play counts;
  - atomic generation-based sync: a failed or cancelled sync leaves the previous snapshot intact;
  - progress reporting while the sync continues in the background.
- Optional fallback server URL:
  - primary server URL is preferred on Wi-Fi;
  - fallback URL is preferred when Wi-Fi is unavailable;
  - automatic request failover between primary and fallback.
- Cleartext HTTP is allowed only for the configured server origins.

### Catalog, library and detail pages

- Home, Explore, Search, Radio, Library and playlists are backed by the synced OpenSubsonic library.
- Standard BitChord album, artist, album-artist, label and song detail screens are populated from the snapshot.
- Album header metadata and discographies use BitChord's standard localized subtitles and release-type/year formatting.
- Multi-artist support:
  - stores OpenSubsonic `artists` arrays on songs and albums;
  - tapping a credit with multiple artists opens an artist picker instead of guessing the first one.
- Artist and label pages show albums, singles/EPs, top songs and similar artists from `getArtistInfo2`.
- Album pages include the Overview section with record label, release type, play count and release date.
- Library improvements:
  - upstream v1.12 Spotify-style list/grid pages for Playlists and Albums, with built-in multi-word search;
  - album sort orders: default alphabetical, title A–Z/Z–A, date added, release date, last played, play count and random;
  - explicit release-date sorting uses release date descending, then album title descending;
  - sort menus from the Library "Show all" pages reuse the app's frosted sort panel;
  - circular artist cards in the Library;
  - search in every Library "Show all" grid, filtering cards by title or subtitle.
- Inherited from upstream v1.12: lock screen player, smart track buffering, the new AutoMix planner, karaoke/vocal-stem updates and other upstream playback and UI fixes.

### Playback, downloads and offline mode

- Streams and downloads come from the configured OpenSubsonic server through the existing BitChord playback pipeline.
- Quality selection maps to OpenSubsonic streaming:
  - raw / lossless passthrough where supported;
  - transcoded bitrate limits for lower quality settings.
- Existing local playback, Cast, equalizer, crossfade and other player features remain available.
- Downloads live in the app's private persistent storage only (no Music-folder export):
  - files are named from the track id plus extension, not title/artist;
  - audio bytes are stored as received, without rewriting tags, fetching a separate cover, or embedding lyrics/artwork;
  - display metadata and artwork continue to come from the app's normal data and Coil image cache.
- Manual scrobbles are submitted back to the server; played state/counts are updated locally.
- Offline mode with three toggles:
  - manual offline;
  - offline when Wi-Fi is disconnected;
  - offline when a VPN is connected.
- While offline, Home, Library, Search, Explore, Radio, History and detail pages are limited to downloaded content, and network scrobbling/prefetch is skipped.

### Lyrics, metadata, Replay and Discord

- Lyrics priority:
  1. OpenSubsonic `getLyricsBySongId`;
  2. embedded lyrics in downloaded files;
  3. existing fallback providers.
- Song info, album overview and metadata screens read from the OpenSubsonic snapshot.
- Replay:
  - imports the server's aggregate `playCount` / `played` history on startup and after sync;
  - avoids double counting locally submitted scrobbles;
  - uses artist artwork from the snapshot;
  - shows album artists rather than individual track artists for compilation albums.
- Discord Rich Presence:
  - uses public Cover Art Archive artwork resolved from album MusicBrainz IDs;
  - authenticated Subsonic cover URLs are never sent to Discord.

### Disabled or unsupported upstream services

The YouTube Music catalog is not used at runtime when the OpenSubsonic backend is active. Other upstream services that are not part of this personal setup — including Spotify/Canvas integration, Drive backup, add-ons and external scrobbling/account integrations — are not supported by this fork.

## Requirements

- Android device (the fork builds the `app` module only).
- An **epoupon/lms** server with its OpenSubsonic API enabled.
- The server URL (and optionally a fallback URL, e.g. a Tailscale/LAN pair).
- Username and either an API key or password.
- For building: JDK 17 and the Android SDK, or the included Nix dev environment.

## Build

The repository includes a Nix flake for the JDK, Android SDK, NDK and Gradle toolchain:

```bash
nix develop --command ./gradlew :app:assembleDevDebug
```

Run unit tests:

```bash
nix develop --command ./gradlew :app:testDevDebugUnitTest :sharedUi:jvmTest
```

Install the debug APK with `adb`:

```bash
adb install -r app/build/outputs/apk/dev/debug/app-dev-arm64-v8a-debug.apk
```

When `keystore.properties` points at an existing release keystore, debug builds
are signed with that same key; without it, Android's default debug key is used.

The desktop, TV and Wear modules are not part of this fork's build or support scope.

## Setup

1. Install the APK.
2. Complete the first-run setup with your epoupon/lms Server URL, optional fallback URL, username and API key/password.
3. Test the connection and run a library sync.
4. Optionally configure the offline-mode toggles in the main settings.
5. Start playing from your synced library.

If the server URL, credentials or snapshot changes, run a manual sync again from the server settings.

## Documentation

Detailed implementation and behavior notes are in [`docs/README.md`](docs/README.md):

- [OpenSubsonic backend](docs/OPENSUBSONIC.md)
- [Playback, downloads and Cast](docs/PLAYBACK_DOWNLOADS.md)
- [Lyrics and metadata](docs/LYRICS_METADATA.md)
- [Library and artists](docs/LIBRARY_AND_ARTISTS.md)
- [Discord Rich Presence](docs/DISCORD_RPC.md)
- [Replay](docs/REPLAY.md)
- [Offline mode and fallback](docs/OFFLINE_AND_FALLBACK.md)
- [Build and upstream maintenance](docs/BUILD_AND_UPSTREAM.md)

## Known limitations

- Tested only with a single **epoupon/lms** server over OpenSubsonic; no other servers are supported.
- One configured server at a time (plus its optional fallback URL), not a multi-server catalog.
- OpenSubsonic has no portable listen-event log, so Replay imports server play counts and attributes them to the last-played timestamp. This is approximate.
- Playlist updates follow LMS's flat, index-based playlist API; reordering is done by rewriting the playlist entries.
- Some external-service entry points inherited from upstream may remain visible or disabled depending on the screen; they are not supported by this fork.
- This is AI-assisted personal software with no support guarantee.

## Credits and license

This project is a fork of [BitChord](https://github.com/TeamBitChord/BitChord). Thanks to the BitChord authors and contributors for the original app, and to [epoupon/lms](https://github.com/epoupon/lms) for the music server this fork is built around.

Licensed under the **GNU General Public License v3.0 (GPLv3)**. See [LICENSE](LICENSE).
