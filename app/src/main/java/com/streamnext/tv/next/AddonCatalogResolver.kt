package com.streamnext.tv.next

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class CatalogTab(
    val id: String,
    val title: String,
    val type: String,
    val url: String
)

object AddonCatalogResolver {

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // Caché en memoria: clave = "$base|$mediaType", valor = lista de pestañas
    private val tabsCache = ConcurrentHashMap<String, List<CatalogTab>>()

    /**
     * Devuelve todas las pestañas navegables de un addon para "movie" o "series".
     */
    fun resolveCatalogTabs(addonUrl: String, mediaType: String): List<CatalogTab> {
        val base = addonUrl
            .removeSuffix("/manifest.json")
            .trimEnd('/')
        if (base.isBlank()) return emptyList()

        val cacheKey = "$base|$mediaType"
        tabsCache[cacheKey]?.let { return it }

        val manifestText = fetchText("$base/manifest.json") ?: return emptyList()
        val root = runCatching { JSONObject(manifestText) }.getOrNull() ?: return emptyList()
        val addonName = root.optString("name").trim()
        val catalogs = root.optJSONArray("catalogs") ?: return emptyList()

        val tabs = mutableListOf<CatalogTab>()
        for (i in 0 until catalogs.length()) {
            val cat = catalogs.optJSONObject(i) ?: continue
            val type = cat.optString("type").trim()
            val id = cat.optString("id").trim()
            if (!type.equals(mediaType, ignoreCase = true) || id.isBlank()) continue

            // Ignorar catálogos que solo funcionan con búsqueda obligatoria
            val extra = cat.optJSONArray("extra")
            val isSearchOnly = (0 until (extra?.length() ?: 0)).any { idx ->
                val ex = extra?.optJSONObject(idx)
                ex?.optString("name") == "search" && ex.optBoolean("isRequired", false)
            }
            if (isSearchOnly) continue

            // Limpia el nombre de la pestaña (ej: "LAT-ADD Recién añadidas" -> "Recién añadidas")
            val rawName = cat.optString("name").trim()
            val cleanTitle = rawName
                .removePrefix(addonName)
                .trim(' ', '-', ':', '|')
                .ifBlank { if (mediaType == "movie") "Películas" else "Series" }

            tabs += CatalogTab(
                id = id,
                title = cleanTitle,
                type = type,
                url = "$base/catalog/$type/$id.json"
            )
        }

        if (tabs.isNotEmpty()) {
            tabsCache[cacheKey] = tabs
        }
        return tabs
    }

    // Mantiene compatibilidad con el catálogo principal (la primera pestaña)
    fun resolveCatalogUrl(addonUrl: String, mediaType: String): String? {
        return resolveCatalogTabs(addonUrl, mediaType).firstOrNull()?.url
    }

    fun clearCache() {
        tabsCache.clear()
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
