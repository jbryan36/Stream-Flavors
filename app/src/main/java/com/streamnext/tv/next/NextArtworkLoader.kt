package com.streamnext.tv.next

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class NextArtworkLoader(
    private val posterClient: NextPosterClient? = null,
    maxCacheKb: Int = 16 * 1024
) {
    private val ioPool = Executors.newFixedThreadPool(3)
    private val memoryCache = object : LruCache<String, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun loadOptimizedThumbnail(
        imageView: ImageView,
        existingPosterUrl: String?,
        imdbId: String?,
        title: String,
        year: String?,
        mediaType: String,
        placeholderResId: Int
    ) {
        val key = imdbId?.takeIf { it.startsWith("tt") } ?: "$mediaType|$title|${year.orEmpty()}"
        imageView.tag = key

        memoryCache.get(key)?.let { cached ->
            imageView.setImageBitmap(cached)
            return
        }

        imageView.setImageResource(placeholderResId)
        val reqW = imageView.width.takeIf { it > 0 } ?: 320
        val reqH = imageView.height.takeIf { it > 0 } ?: 180

        ioPool.execute {
            val targetUrl = existingPosterUrl?.takeIf { it.isNotBlank() }
                ?: posterClient?.resolvePoster(imdbId, title, year, mediaType)
            if (targetUrl.isNullOrBlank()) return@execute

            val bitmap = fetchSampledBitmap(targetUrl, reqW, reqH) ?: return@execute
            memoryCache.put(key, bitmap)

            imageView.post {
                if (imageView.tag == key) {
                    imageView.setImageBitmap(bitmap)
                }
            }
        }
    }

    private fun fetchSampledBitmap(urlStr: String, reqW: Int, reqH: Int): Bitmap? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 2500
            readTimeout = 4000
            instanceFollowRedirects = true
        }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            conn.inputStream.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, reqW, reqH)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val conn2 = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 4000
                instanceFollowRedirects = true
            }
            conn2.inputStream.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun calculateInSampleSize(outW: Int, outH: Int, reqW: Int, reqH: Int): Int {
        var sample = 1
        while (outH / (sample * 2) >= reqH && outW / (sample * 2) >= reqW) {
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    fun release() {
        ioPool.shutdownNow()
        memoryCache.evictAll()
    }
}
