package com.streamnext.tv.next

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object AddonCatalogResolver {

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // Caché en memoria: clave = "$base|$mediaType", valor = catalogId real
    private val catalogIdCache = ConcurrentHashMap<String, String>()

    /**
     * Devuelve la URL completa del catálogo (ej. "$base/catalog/movie/top.json")
     * leyendo dinámicamente el manifest.json de cualquier addon de Stremio.
     */
    fun resolveCatalogUrl(addonUrl: String, mediaType: String): String? {
        val base = addonUrl
            .removeSuffix("/manifest.json")
            .trimEnd('/')
        if (base.isBlank()) return null

        val cacheKey = "$base|$mediaType"
        catalogIdCache[cacheKey]?.let { cachedId ->
            return "$base/catalog/$mediaType/$cachedId.json"
        }

        val manifestJson = fetchText("$base/manifest.json") ?: return null
        val catalogs = runCatching {
            JSONObject(manifestJson).optJSONArray("catalogs")
        }.getOrNull() ?: return null

        var chosenId: String? = null
        for (i in 0 until catalogs.length()) {
            val cat = catalogs.optJSONObject(i) ?: continue
            val type = cat.optString("type").trim()
            val id = cat.optString("id").trim()
            if (!type.equals(mediaType, ignoreCase = true) || id.isBlank()) continue

            val extra = cat.optJSONArray("extra")
            val isSearchOnly = (0 until (extra?.length() ?: 0)).any { idx ->
                val ex = extra?.optJSONObject(idx)
                ex?.optString("name") == "search" && ex.optBoolean("isRequired", false)
            }

            if (!isSearchOnly) {
                chosenId = id
                break
            } else if (chosenId == null) {
                chosenId = id
            }
        }

        val finalId = chosenId ?: return null
        catalogIdCache[cacheKey] = finalId
        return "$base/catalog/$mediaType/$finalId.json"
    }

    fun clearCache() {
        catalogIdCache.clear()
    }

    private fun fetchText(url: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }
}
