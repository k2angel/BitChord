package com.music.bitchord.data

import android.content.Context
import java.io.File

/**
 * Where Coil keeps decoded-artwork bytes on disk.
 *
 * Deliberately in `noBackupFilesDir`, not `cacheDir`: the system treats the
 * cache directory as disposable and may empty it whenever storage is tight,
 * which makes every cover disappear and re-download. It is no-backup rather
 * than plain files so a 100MB picture cache is never offered to Auto Backup or
 * device transfer. The same bounded Coil cache and Settings' clear action
 * still own everything inside it.
 */
object ImageCacheStorage {
    private const val DIR_NAME = "image_cache"

    fun directory(context: Context): File = File(context.noBackupFilesDir, DIR_NAME)

    /** Moves a cache left in the old system-clearable directory to [directory]. */
    fun migrateLegacy(context: Context) {
        migrateLegacyImageCache(
            legacy = File(context.cacheDir, DIR_NAME),
            target = directory(context),
        )
    }

    /**
     * Removes both cache locations before Coil opens them, for a startup with
     * persistent caching switched off. Safe only before the loader is built.
     */
    fun clear(context: Context) {
        File(context.cacheDir, DIR_NAME).deleteRecursively()
        directory(context).deleteRecursively()
    }
}

/**
 * Moves [legacy] into [target] without losing its entries when possible.
 *
 * A rename within app storage is instant and keeps Coil's journal usable. If
 * the target already exists, or a rename/copy cannot finish, only the legacy
 * copy is removed: a fresh cache is preferable to mixing two journals.
 */
internal fun migrateLegacyImageCache(legacy: File, target: File) {
    if (!legacy.isDirectory) return
    if (!target.exists()) {
        target.parentFile?.mkdirs()
        if (legacy.renameTo(target)) return
        target.deleteRecursively()
        val copied = runCatching { legacy.copyRecursively(target, overwrite = true) }.isSuccess
        if (copied) {
            legacy.deleteRecursively()
            return
        }
        target.deleteRecursively()
    }
    legacy.deleteRecursively()
}
