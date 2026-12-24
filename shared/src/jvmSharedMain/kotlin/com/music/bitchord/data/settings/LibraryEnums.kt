package com.music.bitchord.data.settings

/**
 * Stable persisted ordering for a Library "Show all" grid — playlists or
 * albums. Album shelves also offer the release/listening metadata carried by
 * their snapshot cards; playlist shelves keep the title orders.
 */
enum class LibrarySort {
    /** Whatever order the shelf itself arrived in — the catalogue's own. */
    DEFAULT,
    TITLE_ASC,
    TITLE_DESC,

    /** Album shelves: newest added to the server library first. */
    DATE_ADDED,

    /** Album shelves: newest release date first. */
    RELEASE_DATE,

    /** Album shelves: most recently played track first. */
    LAST_PLAYED,

    /** Album shelves: most played first. */
    PLAY_COUNT,

    /** Album shelves: shuffled once per shelf view. */
    RANDOM,
}

/** Display mode for music lists: compact rows or grid cards. */
enum class LibraryViewType {
    LIST,
    GRID,
}
