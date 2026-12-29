package com.music.bitchord

import com.music.bitchord.data.ImageCacheStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ImageCacheStorageTest {

    private fun tempDir(): File = Files.createTempDirectory("image-cache-test").toFile()

    private inline fun withRoots(block: (cacheRoot: File, persistentRoot: File) -> Unit) {
        val cacheRoot = tempDir()
        val persistentRoot = tempDir()
        try {
            block(cacheRoot, persistentRoot)
        } finally {
            cacheRoot.deleteRecursively()
            persistentRoot.deleteRecursively()
        }
    }

    @Test
    fun `the disposable cache keeps its 100 MB cap while the persistent cache is unlimited`() {
        assertEquals(100L * 1024 * 1024, ImageCacheStorage.maxSizeBytes(persistent = false))
        assertEquals(Long.MAX_VALUE, ImageCacheStorage.maxSizeBytes(persistent = true))
    }

    @Test
    fun `persistent caching off uses the disposable cache directory`() = withRoots { cacheRoot, persistentRoot ->
        val dir = ImageCacheStorage.prepareDirectories(cacheRoot, persistentRoot, persistent = false)

        assertEquals(File(cacheRoot, "image_cache").canonicalFile, dir.canonicalFile)
        assertTrue(dir.isDirectory)
        assertFalse(File(persistentRoot, "image_cache").exists())
    }

    @Test
    fun `enabling persistent caching moves the existing cache into app data`() =
        withRoots { cacheRoot, persistentRoot ->
            val old = File(cacheRoot, "image_cache").apply { mkdirs() }
            File(old, "cover").writeText("image bytes")
            File(old, "journal").writeText("cache journal")

            val dir = ImageCacheStorage.prepareDirectories(cacheRoot, persistentRoot, persistent = true)

            val expected = File(persistentRoot, "image_cache")
            assertEquals(expected.canonicalFile, dir.canonicalFile)
            assertEquals("image bytes", File(expected, "cover").readText())
            assertEquals("cache journal", File(expected, "journal").readText())
            assertFalse(old.exists())
        }

    @Test
    fun `an existing persistent cache wins over a stale cache directory`() =
        withRoots { cacheRoot, persistentRoot ->
            File(cacheRoot, "image_cache").apply { mkdirs() }
            File(cacheRoot, "image_cache/stale").writeText("old")
            File(persistentRoot, "image_cache").apply { mkdirs() }
            File(persistentRoot, "image_cache/kept").writeText("new")

            val dir = ImageCacheStorage.prepareDirectories(cacheRoot, persistentRoot, persistent = true)

            assertEquals("new", File(dir, "kept").readText())
            assertFalse(File(dir, "stale").exists())
            assertFalse(File(cacheRoot, "image_cache").exists())
        }

    @Test
    fun `disabling persistent caching moves the cache back to the cache directory`() =
        withRoots { cacheRoot, persistentRoot ->
            val durable = File(persistentRoot, "image_cache").apply { mkdirs() }
            File(durable, "cover").writeText("image bytes")

            val dir = ImageCacheStorage.prepareDirectories(cacheRoot, persistentRoot, persistent = false)

            val expected = File(cacheRoot, "image_cache")
            assertEquals(expected.canonicalFile, dir.canonicalFile)
            assertEquals("image bytes", File(expected, "cover").readText())
            assertFalse(durable.exists())
        }

    @Test
    fun `disabling persistent caching drops the persistent copy when the cache exists`() =
        withRoots { cacheRoot, persistentRoot ->
            File(cacheRoot, "image_cache").apply { mkdirs() }
            File(cacheRoot, "image_cache/kept").writeText("current")
            File(persistentRoot, "image_cache").apply { mkdirs() }
            File(persistentRoot, "image_cache/stale").writeText("stale")

            val dir = ImageCacheStorage.prepareDirectories(cacheRoot, persistentRoot, persistent = false)

            assertEquals("current", File(dir, "kept").readText())
            assertFalse(File(persistentRoot, "image_cache").exists())
        }
}
