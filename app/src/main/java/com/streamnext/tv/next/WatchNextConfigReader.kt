package com.streamnext.tv.next

import android.content.Context
import android.net.Uri

data class WatchNextConfig(
    val tmdbKey: String,
    val addonUrl: String
)

object WatchNextConfigReader {
    private val PROVIDER_URI: Uri = Uri.parse("content://com.ytwatchnext.tv.player/config")
    private const val PREFS_NAME = "streamnext_next_config"
    private const val KEY_TMDB = "saved_tmdb_key"
    private const val KEY_ADDON = "saved_addon_url"

    fun readConfig(
        context: Context,
        fallbackTmdbKey: String,
        fallbackAddonUrl: String
    ): WatchNextConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cachedAddon = prefs.getString(KEY_ADDON, "").orEmpty().trim()
        val cachedTmdb = prefs.getString(KEY_TMDB, "").orEmpty().trim()

        // 1. Si ya tenemos el addon guardado localmente, lo devolvemos sin consultar ytwatchnext
        if (cachedAddon.isNotBlank()) {
            return WatchNextConfig(
                tmdbKey = cachedTmdb.ifBlank { fallbackTmdbKey },
                addonUrl = cachedAddon
            )
        }

        // 2. Si no existe localmente, lo leemos una vez desde ytwatchnext y lo persistimos
        return syncFromRemote(context, fallbackTmdbKey, fallbackAddonUrl)
    }

    fun syncFromRemote(
        context: Context,
        fallbackTmdbKey: String,
        fallbackAddonUrl: String
    ): WatchNextConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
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

                // 3. Guardamos en la config propia de Next si obtuvimos datos reales
                if (remoteUrl.isNotBlank() || remoteKey.isNotBlank()) {
                    prefs.edit().apply {
                        if (remoteUrl.isNotBlank()) putString(KEY_ADDON, remoteUrl)
                        if (remoteKey.isNotBlank()) putString(KEY_TMDB, remoteKey)
                        apply()
                    }
                }

                WatchNextConfig(
                    tmdbKey = remoteKey.ifBlank { fallbackTmdbKey },
                    addonUrl = remoteUrl.ifBlank { fallbackAddonUrl }
                )
            } ?: WatchNextConfig(fallbackTmdbKey, fallbackAddonUrl)
        } catch (e: Exception) {
            android.util.Log.w("WatchNextConfig", "Fallo al leer config remota: ${e.message}")
            WatchNextConfig(fallbackTmdbKey, fallbackAddonUrl)
        }
    }
}
