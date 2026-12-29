package com.music.bitchord

import com.music.bitchord.data.migrateLegacyImageCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ImageCacheStorageTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `legacy cache is moved into persistent storage with its entries intact`() {
        val legacy = File(tmp.root, "cache/image_cache").apply { mkdirs() }
        val entry = File(legacy, "cover-entry").apply { writeText("cached bytes") }
        val target = File(tmp.root, "no_backup/image_cache")

        migrateLegacyImageCache(legacy, target)

        assertFalse(legacy.exists())
        assertTrue(target.isDirectory)
        assertEquals("cached bytes", File(target, entry.name).readText())
    }

    @Test
    fun `an existing persistent cache is kept and the legacy copy is removed`() {
        val legacy = File(tmp.root, "cache/image_cache").apply { mkdirs() }
        File(legacy, "stale-entry").writeText("old")
        val target = File(tmp.root, "no_backup/image_cache").apply { mkdirs() }
        File(target, "current-entry").writeText("current")

        migrateLegacyImageCache(legacy, target)

        assertFalse(legacy.exists())
        assertEquals("current", File(target, "current-entry").readText())
        assertFalse(File(target, "stale-entry").exists())
    }

    @Test
    fun `no legacy cache leaves the persistent location untouched`() {
        val legacy = File(tmp.root, "cache/image_cache")
        val target = File(tmp.root, "no_backup/image_cache")

        migrateLegacyImageCache(legacy, target)

        assertFalse(target.exists())
    }
}
