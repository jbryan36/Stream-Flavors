package com.streamnext.tv.data

import android.content.Context
import android.net.Uri

data class WatchNextConfig(
    val tmdbKey: String,
    val addonUrl: String
)

object WatchNextConfigReader {
    private val PROVIDER_URI: Uri = Uri.parse("content://com.ytwatchnext.tv.player/config")

    fun readConfig(
        context: Context,
        fallbackTmdbKey: String,
        fallbackAddonUrl: String
    ): WatchNextConfig {
        return try {
            context.contentResolver.query(
                PROVIDER_URI,
                arrayOf("tmdb_key", "addon_url"),
                null,
                null,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    return WatchNextConfig(fallbackTmdbKey, fallbackAddonUrl)
                }

                val keyIndex = cursor.getColumnIndex("tmdb_key")
                val urlIndex = cursor.getColumnIndex("addon_url")

                val remoteKey = if (keyIndex >= 0) cursor.getString(keyIndex).orEmpty().trim() else ""
                val remoteUrl = if (urlIndex >= 0) cursor.getString(urlIndex).orEmpty().trim() else ""

                WatchNextConfig(
                    tmdbKey = remoteKey.ifBlank { fallbackTmdbKey },
                    addonUrl = remoteUrl.ifBlank { fallbackAddonUrl }
                )
            } ?: WatchNextConfig(fallbackTmdbKey, fallbackAddonUrl)
        } catch (e: Exception) {
            android.util.Log.w("WatchNextConfig", "fallo al leer config: ${e.message}")
            WatchNextConfig(fallbackTmdbKey, fallbackAddonUrl)
        }
    }
}
