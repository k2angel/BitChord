package com.music.bitchord.data

import android.content.Context
import coil3.SingletonImageLoader
import com.music.bitchord.data.settings.AppSettings
import java.io.File

/**
 * Where Coil's artwork disk cache lives.
 *
 * Off by default the cache stays in `cacheDir`, disposable as before: Android
 * may reclaim it and a version update clears it. With persistent caching on it
 * moves to `noBackupFilesDir`, which neither the system cache cleaner nor an
 * app update touches. It is no-backup rather than `filesDir` so a 100 MB cache
 * is never offered to Auto Backup or device transfer.
 */
object ImageCacheStorage {
    internal const val DIR_NAME = "image_cache"
    internal const val DISPOSABLE_MAX_BYTES = 100L * 1024 * 1024

    /**
     * The disposable cache keeps its 100 MB cap; the persistent cache has no
     * app-side ceiling and is removed only by Settings' clear action or the
     * user clearing app data.
     */
    fun maxSizeBytes(persistent: Boolean): Long =
        if (persistent) Long.MAX_VALUE else DISPOSABLE_MAX_BYTES

    /** Prepares and returns the directory for the current setting. */
    fun prepare(context: Context, persistent: Boolean): File = synchronized(this) {
        prepareDirectories(context.cacheDir, context.noBackupFilesDir, persistent)
    }

    /**
     * Rebuilds the singleton image loader after the setting changed, moving
     * the cache between directories and switching new requests to it without
     * waiting for a process restart.
     */
    fun reconfigure(context: Context) {
        val app = context.applicationContext
        synchronized(this) {
            val old = runCatching { SingletonImageLoader.get(app) }.getOrNull()
            old?.shutdown()
            // ImageLoader.shutdown() does not close its disk cache; close the
            // journal before moving the directory underneath it.
            runCatching { old?.diskCache?.shutdown() }
            SingletonImageLoader.reset()
            // newImageLoader() prepares the directory, but doing it here makes
            // the switch explicit and keeps the order (shutdown -> move -> open).
            prepare(app, AppSettings.persistentImageCache.value)
            SingletonImageLoader.get(app)
        }
    }

    /**
     * Picks the active directory and moves the cache from the other one when
     * needed. A rename within app storage keeps every entry; a copy is only a
     * fallback. Stale duplicates are dropped rather than merged: the image
     * cache's journal follows its directory and cannot be combined safely.
     */
    internal fun prepareDirectories(cacheRoot: File, persistentRoot: File, persistent: Boolean): File {
        val transientDir = File(cacheRoot, DIR_NAME)
        val persistentDir = File(persistentRoot, DIR_NAME)
        val target = if (persistent) persistentDir else transientDir
        val stale = if (persistent) transientDir else persistentDir
        if (stale.exists()) {
            if (!target.exists()) {
                moveDirectory(stale, target)
            } else {
                stale.deleteRecursively()
            }
        }
        if (!target.exists()) target.mkdirs()
        return target
    }

    private fun moveDirectory(source: File, target: File) {
        target.parentFile?.mkdirs()
        if (source.renameTo(target)) return
        val copied = runCatching {
            source.copyRecursively(target, overwrite = true)
            true
        }.getOrDefault(false)
        if (copied) {
            source.deleteRecursively()
        } else {
            target.deleteRecursively()
            source.deleteRecursively()
        }
    }
}
