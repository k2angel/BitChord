package com.music.bitchord.data

import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ImageResult
import com.music.bitchord.data.settings.AppSettings

/**
 * Applies the "Keep image cache" switch to every Coil request.
 *
 * When off, artwork still uses Coil's in-memory cache for the current process
 * but nothing is read from or written to the app-data disk cache. That keeps
 * the toggle effective immediately without rebuilding the singleton loader.
 */
class ImageCachePolicy : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        if (AppSettings.keepImageCache.value) return chain.proceed()
        val request = chain.request.newBuilder()
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
        return chain.withRequest(request).proceed()
    }
}
