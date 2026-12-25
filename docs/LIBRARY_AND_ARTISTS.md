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

## Library "Albums" Show all sorting

`LibrarySort` adds `DATE_ADDED`, `RELEASE_DATE`, `LAST_PLAYED`, `PLAY_COUNT`
and `RANDOM` alongside the existing default/title orders. The sort menu shows
the extra options only for album shelves; playlist shelves keep the title
orders. Album shelves and grids default to newest release date first (the
server's `releaseDate`, falling back to `year`), and artist/label discographies
use the same release-date-descending order.

`ShelfItem` carries the metadata `LibraryScreen.sortedForLibrary` needs:

- `addedAt`: album `created` timestamp from the server library.
- `releaseDate`: existing album release date / year fallback.
- `lastPlayed`: latest `songs.played` timestamp among the album's tracks.
- `playCount`: `max(album.playCount, sum(song.playCount))`.

Label pages (`buildLabelPage`) query only the matching albums' songs in
chunked `albumId IN (...)` statements, rather than loading the whole `songs`
table and filtering in memory; together with v6's capped comments this avoids
CursorWindow overflow on large libraries. The complete label track list is
kept for Play/Shuffle, while the screen itself shows the top 20.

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
- `getArtistInfo2.similarArtist` is stored and rendered as the localized
  "Fans might also like" / Japanese "おすすめのアーティスト" shelf on
  artist/album-artist pages (omitted offline).
- Generated card subtitles and detail metadata follow BitChord's standard
  formats and localized strings: discography cards show the localized year
  (`2026年`) or `Single/EP • year`, search/browse rows show
  `Release type • artist • year`, and album detail headers split the standard
  `artist • release type • year` line. Metadata uses the standard track-count
  and hours+minutes playtime resources (so long albums show `1時間5分` rather
  than only minutes). Backend-generated labels, counts, and mood cards are
  localized through the app's string resources, with Japanese section titles
  such as `シングルと EP` and `おすすめのアーティスト`.


- Artists without top tracks still resolve through their albums; label pages
  use all tracks from the label's albums for the same Play/Shuffle list while
  showing the top 20.

## Circular Library artists

`ShelfCard` accepts `circularArtwork`; `LibraryGridShelf` and
`LibraryGridPage` pass it for artist items (`ar-`, `UC…`, `label:` browse ids),
clipping artwork and border to `CircleShape`. Other card types keep the
rounded-square artwork.
