package com.streamnext.tv.data

import android.content.Context
import android.net.Uri

data class WatchNextConfig(
    val imdbKey: String,
    val addonUrl: String
)

object WatchNextConfigReader {
    private val PROVIDER_URI: Uri = Uri.parse("content://com.ytwatchnext.tv.player/config")

    fun readConfig(
        context: Context,
        fallbackImdbKey: String,
        fallbackAddonUrl: String
    ): WatchNextConfig {
        return try {
            context.contentResolver.query(
                PROVIDER_URI,
                arrayOf("imdb_key", "addon_url"),
                null,
                null,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    return WatchNextConfig(fallbackImdbKey, fallbackAddonUrl)
                }

                val keyIndex = cursor.getColumnIndex("imdb_key")
                val urlIndex = cursor.getColumnIndex("addon_url")

                val remoteKey = if (keyIndex >= 0) cursor.getString(keyIndex).orEmpty().trim() else ""
                val remoteUrl = if (urlIndex >= 0) cursor.getString(urlIndex).orEmpty().trim() else ""

                WatchNextConfig(
                    imdbKey = remoteKey.ifBlank { fallbackImdbKey },
                    addonUrl = remoteUrl.ifBlank { fallbackAddonUrl }
                )
            } ?: WatchNextConfig(fallbackImdbKey, fallbackAddonUrl)
        } catch (_: Exception) {
            WatchNextConfig(fallbackImdbKey, fallbackAddonUrl)
        }
    }
}
