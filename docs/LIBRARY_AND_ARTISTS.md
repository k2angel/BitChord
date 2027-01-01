# Library presentation and artist navigation

## Multi-artist credits

OpenSubsonic `search3` returns an `artists` array (`{id, name}`) on songs and
albums in addition to the display `artist` string. Sync stores that array as a
JSON string in `songs.artistCredits` and `albums.artistCredits` (schema v5).
Rows that predate v5 or have no array fall back to the single `artist` /
`artistId` pair.

- `SubsonicBackendImpl` decodes the credits into `Song.artists` and
  `DetailPage.albumArtists` (also `SongPage.albumArtists` and
  `MainViewModel`'s detail state).
- `artistCredits(...)` in the player splits the display line around the stored
  artist names, so each linked name is tappable.
- Opening an artist from the player credit line, the track menu's "Open artist"
  row, or an album header routes through `MainActivity.chooseArtist`:
  - one credited artist opens the page immediately;
  - two or more open `ArtistPickerDialog` with every credited name, and the
    selected entry opens that artist's page (name-only entries are resolved by
    exact name lookup).
- `ArtistPickerDialog` takes a generic `title` / `subtitle` / `artists` list
  rather than a `Song`.

## List-view subtitles and downloaded release metadata

- The Spotify-style Library list view shows each album's own release type
  (`Album • Artist`, `EP • Artist`, `Single • Artist`); it only prefixes the
  generic Album label when the subtitle is empty. Playlist rows keep
  `Playlist • owner`.
- Downloaded whole releases are persisted as only `SavedCollection(id, videoIds)`:
  titles, subtitles, covers, release type and playlist/album distinction are not
  stored in the download record. This also applies to existing records: old
  extra JSON fields decode harmlessly and future writes contain only id and
  track ids.
- Display metadata is resolved from the local OpenSubsonic snapshot by
  `SubsonicBackend.downloadedCollectionInfo(ids)` and kept in
  `MainViewModel.downloadedCollectionInfo`, refreshed when download records,
  saved tracks, local playlists or a successful sync change. Albums reuse the
  normal album card subtitle (`Release type • Artist`, no year) and the normal
  album page header (`Artist • Release type • Year` for the detail header).
- If an album/playlist is no longer in the snapshot, the resolver falls back to
  the downloaded tracks' saved metadata (album/artist/cover); local imported
  playlists resolve from `LocalPlaylistStore`. The Library On Device shelf and
  Downloads folder both use this resolved metadata.
- Opening an album from a track menu or player never carries the track's own
  artwork onto the album page: the release header artwork wins, with the
  caller's image only as a fallback when the header has none. Opening the
  release already shown on top also does not push a second copy of the page,
  so Back leaves the album instead of landing on the same album again.
- Downloaded albums and synced playlists keep their normal release id and open
  the common album/playlist page from On Device and the Downloads folder, so
  album Overview metadata, library state, artist links, downloaded badges and
  the full online listing / offline downloaded-only filtering match Library
  and Search. `Downloads.pageIdFor()` remains only as a legacy `local:playlist:`
  page id accepted by `MainViewModel` for older navigation/records; local
  imported playlists still use their local page.

## Library "Albums" Show all sorting

`LibrarySort` adds `DATE_ADDED`, `RELEASE_DATE`, `LAST_PLAYED`, `PLAY_COUNT`
and `RANDOM` alongside the existing default/title orders. The sort menu shows
the extra options only for album shelves; playlist shelves keep the title
orders. Library album shelves and grids keep their fixed alphabetical default
order; `RELEASE_DATE` is an explicit option sorted by release date descending
with album title descending as the tie-breaker. Artist/label discographies and
album download/genre lists use that release-date/title-descending order. The
Library "Show all" sort menu is drawn on the same frosted panel as the
release-page sort menu.

`ShelfItem` carries the metadata `LibraryScreen.sortedForLibrary` needs:

- `addedAt`: album `created` timestamp from the server library.
- `releaseDate`: existing album release date / year fallback.
- `lastPlayed`: latest `songs.played` timestamp among the album's tracks.
- `playCount`: LMS-equivalent `albums_effective.playCount` (minimum effective
  track play count across the album, including pending local scrobbles).

The Library "On Device" shelf gets these album fields from the existing
Library Albums shelf cards by browse id instead of storing them on
`DownloadedCollectionInfo`. The Show all grid reuses the live On Device cards,
and opening an album shelf still refreshes the local library snapshot.

Label pages (`buildLabelPage`) query only the matching albums' songs in
chunked `albumId IN (...)` statements, rather than loading the whole `songs`
table and filtering in memory; together with v6's capped comments this avoids
CursorWindow overflow on large libraries. The complete label track list is
kept for Play/Shuffle, while the screen itself shows the top 20.

Upstream v1.12's `SpotifyStyleLibraryPage` is used for the Library's Playlists
and Albums "Show all" pages: it has its own always-available multi-word search
and list/grid toggle. For those two shelves the sort row opens the same app-level
frosted sort menu as the rest of the Library instead of a Material dropdown, and
the sorted shelf still applies the fork's full album sort orders. Other Library
"Show all" grids keep the fork's top-bar search control, which opens a filter
field above the grid that narrows cards by title or subtitle, case-insensitively,
without changing the selected sort; clearing or closing the field restores the
full grid and resets the scroll to the top. The "New playlist" card stays visible
only while the query is empty, and an empty result shows the standard no-match
message.

`SubsonicBackendImpl.library()` computes album last-played/play-count stats
from the local snapshot for both normal and offline album shelves. The
Library `Show all` route reads the live shelf from `libraryState` by title and
refreshes the Library feed when opened for an album shelf, so local plays made
since the last feed load are reflected. Changing sort scrolls the grid back to
the top; `RANDOM` uses a seed remembered per shelf title + sort so scrolling
does not reshuffle the grid.

## Detail-page parity with BitChord

Album, artist, album-artist and label routes all open the app's standard
BitChord `DetailScreen` (release layout for albums, artist layout for the
other three, with the album Overview section kept). The Subsonic backend now
fills the fields those screens use:

- Artist/album-artist pages credit every album whose `artistCredits` contains
  the artist, not only `artistId = ...`.
- Top songs include track-credit and album-artist tracks and sort by
  `playCount` then last played, so the display shows the top 20 while Play and
  Shuffle still queue the full matching list. Landing-page lookups remain capped
  at 6.
- `getArtistInfo2.similarArtist` is stored and rendered as the
  "Similar artists" shelf on artist/album-artist pages (omitted offline);
  Japanese displays it as `おすすめのアーティスト`.
- In Subsonic mode the player's output label uses `this_phone` ("This phone")
  rather than passing the server login name into `personal_phone`.
- Discography cards use BitChord's standard subtitle formats: localized year
  (`2026年`) for albums and `Single/EP • year` for singles/EPs. Search/browse
  rows use `Release type • artist • year`, with Japanese section title
  `シングルと EP`. Previously unlocalized backend labels stay as they were.
- The album detail screen uses BitChord's upstream `headerLines` unchanged.
  The backend supplies `artist • localized type • localized year`, so as on
  upstream the credit line includes the artist, localized release type and
  year, while the metadata line shows release type, track count and
  hours+minutes playtime. The album Overview section remains.

- Artists without top tracks still resolve through their albums; label pages
  use all tracks from the label's albums for the same Play/Shuffle list while
  showing the top 20.

## Circular Library artists

`ShelfCard` accepts `circularArtwork`; `LibraryGridShelf` and
`LibraryGridPage` pass it for artist items (`ar-`, `UC…`, `label:` browse ids),
clipping artwork and border to `CircleShape`. Other card types keep the
rounded-square artwork.
