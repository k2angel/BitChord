package com.music.bitchord

import com.music.bitchord.data.AppUpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Test

/** The update checker points at this fork's releases, not upstream BitChord. */
class UpdateRepoChoiceTest {

    @Test
    fun `update checks target only this fork`() {
        assertEquals("k2angel/BitChord", AppUpdateChecker.RELEASE_REPO)
    }
}
