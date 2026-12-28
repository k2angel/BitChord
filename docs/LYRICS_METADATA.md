# Lyrics, metadata, and UI

## Lyric priority
1. OpenSubsonic `getLyricsBySongId` (`SubsonicLyrics.kt`)
2. Embedded lyrics in downloaded files (`EmbeddedLyrics.forUri`)
3. External lyric providers (existing `LyricsRepository`) and translation

`PlaybackService.loadLyricsForCurrentTrack` and `MainViewModel.loadLyrics` both use the
same priority. Subsonic structured lyrics
`lyricsList.structuredLyrics[].line[].value/start` are converted to `LyricLine`.
They then go through the same instrumental pass as other sources: note-only lines
(`♪`, `♫`, `🎶`) and timed blank lines become instrumental breaks, a long intro gets a
leading break, and a pure-music notice (such as `纯音乐，请欣赏`) is treated as no lyrics
so the embedded and external fallbacks can run.

## Metadata collection
- From `search3` during sync:
  - Songs: title / artist / album / duration / track / disc / year / genre / suffix /
    bitRate / contentType / MBID / coverArt / played / playCount / comment
  - Albums: releaseDate / originalReleaseDate / recordLabels / releaseTypes / playCount /
    MBID / year / genre
  - Artists: name / sortName / coverArt / MBID / albumCount
- Enrichment APIs: `getArtistInfo2` (biography / MBID), `getAlbumInfo2` (MBID),
  `getSong` (fill empty song fields).
- `[no label]` / `no label` is treated as no label.

## Album screen
- Header metadata: album type · year · N Tracks · M min
  - Units are localized (Japanese `N 曲` / `M 分`, English `N tracks` / `M min`).
  - Type is derived from `releaseTypes` using priority (single > ep > album > compilation > ...)
    and localized.
- "Overview" section below the track list:
  - Item headings (`titleMedium`) and values (`bodyMedium`).
  - Values are indented 8dp and use `palette.onBackgroundVariant`, same as subtitles.
  - Items: record label (tapping opens the label page) → album type → play count
    (numeric only) → release date.
  - Empty items are hidden.
- Album header credit tap navigates to `DetailPage.albumArtist` (album artist from the
  `artists` table), not the first track artist.

## Artist / label screens
- Sections are localized as Albums / Singles & EPs.
- Latest release is selected from `ShelfItem.releaseDate` / `releaseType` and shown above
  Top songs.
- Album list cards do not show release date/year (shared by all album lists),
  including the Library's On Device shelf and the Downloads folder's album
  cards; downloaded album metadata is resolved from the snapshot rather than
  stored in the download record.
- The label page opens `label:<name>` as an ARTIST page and uses the same layout as artist
  pages for that label's albums, singles/EPs, and top songs.

## Song info
- `SongInfoRepository.load` calls `SubsonicBackend.songInfo` when Subsonic is configured.
- The original layout is preserved: Album / Release date / Plays or views / Likes / Comments.
  - album: DB album
  - releaseDate: `album.releaseDate` or year
  - views: `track.playCount`
  - likes: `★` (starred) / `—`
  - comments: `track.comment` (imported on the next sync)
