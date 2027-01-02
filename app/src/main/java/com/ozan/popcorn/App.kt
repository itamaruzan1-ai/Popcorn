package com.ozan.popcorn

import android.app.Application
import android.graphics.Bitmap
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache

class App : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        Net.init(cacheDir); Store.init(this); Kept.init(this); Catalog.init(this); Taste.init(this); Turn.init(this); Trailers.init(this)
        Prefs.init(this); Voice.init(); Addons.init(this); Gemini.init(this); Link.init(this); HomeRow.init(this)
    }

    override fun newImageLoader() = ImageLoader.Builder(this)
        .okHttpClient { Net.client.newBuilder().cache(null).build() }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.2).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("pictures")).maxSizeBytes(200L * 1024 * 1024).build() }
        .bitmapConfig(Bitmap.Config.HARDWARE).respectCacheHeaders(false).build()
}
