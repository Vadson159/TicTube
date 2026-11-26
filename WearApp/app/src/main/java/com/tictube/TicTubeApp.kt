package com.tictube

import android.app.Application
import android.util.Log
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import java.util.Locale

/**
 * Application entry point.
 * Initializes [NewPipe] with [DownloaderImpl] and configures a Wear OS-tuned
 * Coil [ImageLoader] (RGB_565 bitmaps, bounded heap & disk caches).
 */
class TicTubeApp : Application(), ImageLoaderFactory {

    companion object {
        private const val TAG = "TicTubeApp"
    }

    override fun onCreate() {
        super.onCreate()
        try {
            val locale = Locale.getDefault()
            val lang = locale.language.ifBlank { "en" }
            val country = locale.country.ifBlank { "US" }
            NewPipe.init(
                DownloaderImpl.getInstance(),
                Localization(lang, country),
                ContentCountry(country)
            )
            Log.i(TAG, "NewPipeExtractor initialized ($lang-$country)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize NewPipeExtractor", e)
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.15)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(32L * 1024L * 1024L) // 32 MB
                    .build()
            }
            .allowRgb565(true)
            .respectCacheHeaders(false)
            .crossfade(140)
            .build()
    }
}
