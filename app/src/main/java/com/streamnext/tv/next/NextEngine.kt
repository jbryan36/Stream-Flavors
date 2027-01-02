package com.streamnext.tv.next

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap

class NextEngine(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sectionCache = ConcurrentHashMap<String, List<NextSection>>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // Memoria 100% volátil: vive solo mientras el player está abierto
    private val sessionCache = mutableMapOf<String, List<NextItem>>()

    private data class CachedMatch(
        val tmdbId: String,
        val imdbId: String,
        val mediaType: String,
        val title: String
    )

    fun loadSectionsForPlayback(
    baseUrl: String,
    cacheKey: String = baseUrl,
    onReady: (List<NextSection>) -> Unit
) {
    scope.launch(Dispatchers.IO) {
        sectionCache[cacheKey]?.let { cached ->
            withContext(Dispatchers.Main) { onReady(cached) }
            return@launch
        }

        val sections = fetchAddonSections(baseUrl)
        if (sections.isNotEmpty()) {
            sectionCache[cacheKey] = sections
            withContext(Dispatchers.Main) { onReady(sections) }
        }
    }
}

    fun loadForPlayback(
        imdbId: String,
        mediaType: String, // "movie" o "series"
        rawTitle: String,
        season: Int = 1,
        currentEpisode: Int = 1,
        onReady: (sectionTitle: String, items: List<NextItem>) -> Unit
    ) {
        scope.launch {
            val cachedMatch = if (!imdbId.trim().startsWith("tt")) findInMatchCache(rawTitle) else null

            val cleanTt = imdbId.trim().substringBefore(":")
                .takeIf { it.startsWith("tt") }
                ?: cachedMatch?.imdbId.orEmpty()

            val effectiveType = if (cachedMatch != null && cachedMatch.mediaType.isNotBlank()) {
                cachedMatch.mediaType
            } else {
                mediaType
            }
            val effectiveTitle = cachedMatch?.title?.takeIf { it.isNotBlank() } ?: rawTitle

            // Dentro de NextEngine.kt, reemplaza el `if (!cleanTt.startsWith("tt")) return@launch` y el final de `loadForPlayback`:

            if (!cleanTt.startsWith("tt")) {
            val previewCatalog = fetchCatalogPreviewFromConfig()
            if (previewCatalog.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    onReady("Catálogo sugerido", previewCatalog)
                    }
                }
               return@launch
            }

            val isSeries = effectiveType.equals("series", ignoreCase = true)
            val cacheKey = "${effectiveType}_${cleanTt}_s$season"

            sessionCache[cacheKey]?.let { cached ->
                val updated = markCurrent(cached, cleanTt, currentEpisode, isSeries)
                val header = if (isSeries) "Temporada $season" else "Más de esta saga"
                withContext(Dispatchers.Main) {
                    onReady(header, updated)
                }
                return@launch
            }

            val result = if (isSeries) {
                fetchCinemetaSeries(cleanTt, season, currentEpisode)
            } else {
                val apiKey = readTmdbKeyFromWatchNext()
                val tmdbList = if (apiKey.isNotBlank()) {
                    fetchTmdbCollectionByTt(cleanTt, apiKey)
                } else {
                    emptyList()
                }
                tmdbList.ifEmpty { fetchImdbConnectionsByTt(cleanTt, effectiveTitle) }
            }

            if (result.isNotEmpty()) {
                sessionCache[cacheKey] = result
                val header = if (isSeries) "Temporada $season" else "Más de esta saga"
                withContext(Dispatchers.Main) {
                    onReady(header, result)
                }
            }
        }
    }

private fun fetchCatalogPreviewFromConfig(): List<NextItem> {
    return try {
        val config = WatchNextConfigReader.readConfig(
            context = appContext,
            fallbackTmdbKey = "",
            fallbackAddonUrl = "https://strem.io"
        )
        val baseUrl = config.addonUrl.removeSuffix("/manifest.json").trimEnd('/')
        val catalogUrl = "$baseUrl/catalog/series/top.json"

        val body = executeGet(catalogUrl) ?: return emptyList()
        val metas = JSONObject(body).optJSONArray("metas") ?: return emptyList()

        val items = mutableListOf<NextItem>()
        val limit = minOf(metas.length(), 12)
        for (i in 0 until limit) {
            val meta = metas.getJSONObject(i)
            val id = meta.optString("id", "")
            val title = meta.optString("name", "")
            val year = meta.optString("releaseInfo", "").take(4).ifBlank { "Catálogo" }
            val poster = meta.optString("poster", "").ifBlank { null }

            if (id.isNotBlank() && title.isNotBlank()) {
                items.add(
                    NextItem(
                        id = id,
                        badge = year,
                        title = title,
                        thumbnailUrl = poster,
                        isCurrent = false,
                        payload = mapOf(
                            "imdbId" to id,
                            "title" to title,
                            "mediaType" to "series"
                        )
                    )
                )
            }
        }
        items
    } catch (_: Exception) {
        emptyList()
    }
}


    /**
     * Lee directo de match_cache_24h.json sin acoplar com.streamnext.tv.data
     */
    private fun findInMatchCache(rawTitle: String): CachedMatch? {
        val file = File(appContext.filesDir, "match_cache_24h.json")
        if (!file.exists()) return null

        val normQuery = rawTitle.lowercase(Locale.US)
            .replace(Regex("""S\d+E\d+.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\b\d+x\d+.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()
        if (normQuery.isBlank()) return null

        return try {
            val root = JSONObject(file.readText())
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val obj = root.optJSONObject(k) ?: continue
                val storedTitle = obj.optString("title", "")
                val normStored = storedTitle.lowercase(Locale.US)
                    .replace(Regex("""[^a-z0-9]+"""), " ")
                    .trim()

                if (normStored == normQuery || k.endsWith(":$normQuery") || normQuery.startsWith(normStored)) {
                    val res = obj.optJSONObject("resolved") ?: continue
                    val tt = res.optString("imdbId", "")
                    val tmdb = res.optString("tmdbId", "")
                    val type = res.optString("mediaType", "movie")
                    val title = res.optString("title", storedTitle)
                    if (tt.startsWith("tt") || tmdb.isNotBlank()) {
                        return CachedMatch(tmdb, tt, type, title)
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Lee tmdb_key directo del ContentProvider de WatchNext sin acoplar com.streamnext.tv.data
     */
    private fun readTmdbKeyFromWatchNext(): String {
        return try {
            val uri = Uri.parse("content://com.ytwatchnext.tv.player/config")
            appContext.contentResolver.query(
                uri,
                arrayOf("tmdb_key"),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex("tmdb_key")
                    if (idx >= 0) cursor.getString(idx).orEmpty().trim() else ""
                } else ""
            }.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * SERIES: Cinemeta directo por tt
     */
    private fun fetchCinemetaSeries(seriesTt: String, season: Int, currentEpisode: Int): List<NextItem> {
        return try {
            val cinemetaUrl = Uri.Builder()
                .scheme("https")
                .authority("v3-cinemeta.strem.io")
                .appendPath("meta")
                .appendPath("series")
                .appendPath("$seriesTt.json")
                .build()
                .toString()
            val body = executeGet(cinemetaUrl) ?: return emptyList()
            ?: return emptyList()
            val videos = JSONObject(body).optJSONObject("meta")?.optJSONArray("videos")
                ?: return emptyList()

            val list = mutableListOf<NextItem>()
            for (i in 0 until videos.length()) {
                val ep = videos.getJSONObject(i)
                if (ep.optInt("season", -1) == season) {
                    val epNum = ep.optInt("episode", i + 1)
                    val epTitle = ep.optString("title", "Episodio $epNum")
                    val epId = ep.optString("id", "$seriesTt:$season:$epNum")
                    val thumb = ep.optString("thumbnail", "").ifBlank { null }

                    list.add(
                        NextItem(
                            id = epId,
                            badge = "T$season E$epNum",
                            title = epTitle,
                            thumbnailUrl = thumb,
                            isCurrent = (epNum == currentEpisode),
                            payload = mapOf(
                                "imdbId" to seriesTt,
                                "season" to season,
                                "episode" to epNum,
                                "title" to epTitle,
                                "mediaType" to "series"
                            )
                        )
                    )
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

        /**
     * COMODÍN PELÍCULAS: TMDB Collection por tt
     */
    private fun fetchTmdbCollectionByTt(currentTt: String, apiKey: String): List<NextItem> {
        return try {
            val findUrl = Uri.Builder()
                .scheme("https")
                .authority("api.themoviedb.org")
                .appendPath("3")
                .appendPath("find")
                .appendPath(currentTt)
                .appendQueryParameter("api_key", apiKey)
                .appendQueryParameter("external_source", "imdb_id")
                .build()
                .toString()

            val findJson = executeGet(findUrl) ?: return emptyList()
            val movieResults = JSONObject(findJson).optJSONArray("movie_results") ?: return emptyList()
            if (movieResults.length() == 0) return emptyList()

            val tmdbMovieId = movieResults.getJSONObject(0).optInt("id", -1)
            if (tmdbMovieId == -1) return emptyList()

            val detailUrl = Uri.Builder()
                .scheme("https")
                .authority("api.themoviedb.org")
                .appendPath("3")
                .appendPath("movie")
                .appendPath(tmdbMovieId.toString())
                .appendQueryParameter("api_key", apiKey)
                .appendQueryParameter("language", "es-ES")
                .build()
                .toString()

            val detailJson = executeGet(detailUrl) ?: return emptyList()
            val collectionId = JSONObject(detailJson)
                .optJSONObject("belongs_to_collection")
                ?.optInt("id", -1) ?: -1
            if (collectionId == -1) return emptyList()

            val colUrl = Uri.Builder()
                .scheme("https")
                .authority("api.themoviedb.org")
                .appendPath("3")
                .appendPath("collection")
                .appendPath(collectionId.toString())
                .appendQueryParameter("api_key", apiKey)
                .appendQueryParameter("language", "es-ES")
                .build()
                .toString()

            val colJson = executeGet(colUrl) ?: return emptyList()
            val parts = JSONObject(colJson).optJSONArray("parts") ?: return emptyList()

            val sortedParts = mutableListOf<JSONObject>()
            for (i in 0 until parts.length()) {
                sortedParts.add(parts.getJSONObject(i))
            }
            sortedParts.sortBy { it.optString("release_date", "9999-99-99") }

            val items = mutableListOf<NextItem>()
            for (part in sortedParts) {
                val partTmdbId = part.optInt("id", -1)
                val partTitle = part.optString("title", "")
                val year = part.optString("release_date", "").take(4).ifBlank { "Saga" }
                val rawBackdrop = part.optString("backdrop_path", "")
                val backdrop = if (rawBackdrop.isNotBlank() && rawBackdrop != "null") {
                    "https://tmdb.org"
                } else {
                    null
                }

                val extUrl = Uri.Builder()
                    .scheme("https")
                    .authority("api.themoviedb.org")
                    .appendPath("3")
                    .appendPath("movie")
                    .appendPath(partTmdbId.toString())
                    .appendQueryParameter("api_key", apiKey)
                    .build()
                    .toString()

                val extJson = executeGet(extUrl) ?: continue
                val partTt = JSONObject(extJson).optString("imdb_id", "")

                if (partTt.startsWith("tt") && partTitle.isNotBlank()) {
                    items.add(
                        NextItem(
                            id = partTt,
                            badge = year,
                            title = partTitle,
                            thumbnailUrl = backdrop,
                            isCurrent = (partTt == currentTt),
                            payload = mapOf(
                                "imdbId" to partTt,
                                "title" to partTitle,
                                "mediaType" to "movie"
                            )
                        )
                    )
                }
            }
            if (items.size > 1) items else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * FALLBACK PELÍCULAS: Ficha directa por tt si no hay key o no pertenece a colección
     */
    private fun fetchImdbConnectionsByTt(currentTt: String, rawTitle: String): List<NextItem> {
        return try {
            val imdbUrl = Uri.Builder()
                .scheme("https")
                .authority("www.imdb.com")
                .appendPath("title")
                .appendPath(currentTt)
                .appendPath("")
                .build()
                .toString()

            val req = Request.Builder()
                .url(imdbUrl)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                )
                .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val html = resp.body?.string() ?: return emptyList()

                val linkRegex = Regex(
                    """href="/title/(tt\d+)/[^"]*"[^>]*>([^<]{2,100})</a>""",
                    RegexOption.IGNORE_CASE
                )

                val seen = linkedMapOf<String, NextItem>()
                seen[currentTt] = NextItem(
                    id = currentTt,
                    badge = "Actual",
                    title = rawTitle,
                    isCurrent = true,
                    payload = mapOf(
                        "imdbId" to currentTt,
                        "title" to rawTitle,
                        "mediaType" to "movie"
                    )
                )

                for (match in linkRegex.findAll(html)) {
                    val foundTt = match.groupValues[1]
                    val foundTitle = match.groupValues[2].trim()

                    if (foundTt != currentTt && !seen.containsKey(foundTt) && isValidTitle(foundTitle)) {
                        seen[foundTt] = NextItem(
                            id = foundTt,
                            badge = "Relacionada",
                            title = foundTitle,
                            isCurrent = false,
                            payload = mapOf(
                                "imdbId" to foundTt,
                                "title" to foundTitle,
                                "mediaType" to "movie"
                            )
                        )
                    }
                    if (seen.size >= 8) break
                }

                val list = seen.values.toList()
                if (list.size > 1) list else emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

   private fun fetchAddonSections(baseUrl: String): List<NextSection> {
    val cleanBase = baseUrl.removeSuffix("/manifest.json").trimEnd('/')
    if (cleanBase.isBlank()) return emptyList()

    val manifestBody = executeGet("$cleanBase/manifest.json") ?: return emptyList()
    val catalogs = runCatching { JSONObject(manifestBody).optJSONArray("catalogs") }
        .getOrNull() ?: return emptyList()

    return (0 until minOf(catalogs.length(), 4)).mapNotNull { i ->
        val cat = catalogs.optJSONObject(i) ?: return@mapNotNull null
        val type = cat.optString("type").trim()
        val id = cat.optString("id").trim()
        if (type.isBlank() || id.isBlank()) return@mapNotNull null

        val catalogUrl = "$cleanBase/catalog/$type/$id.json"
        val items = parseAddonCatalog(catalogUrl, defaultType = type)
        if (items.isNotEmpty()) {
            NextSection(
                title = cat.optString("name", "Catálogo").ifBlank { "Catálogo" },
                isPosterStyle = false,
                items = items
            )
        } else {
            null
        }
    }
}

private fun parseAddonCatalog(url: String, defaultType: String): List<NextItem> {
    val body = executeGet(url) ?: return emptyList()
    val metas = runCatching { JSONObject(body).optJSONArray("metas") }
        .getOrNull() ?: return emptyList()

    val out = ArrayList<NextItem>(minOf(metas.length(), 12))
    val limit = minOf(metas.length(), 12)
    for (i in 0 until limit) {
        val meta = metas.optJSONObject(i) ?: continue
        val id = meta.optString("id").trim()
        val title = meta.optString("name").trim()
        if (id.isBlank() || title.isBlank()) continue

        val year = meta.optString("releaseInfo").take(4).ifBlank { "Catálogo" }
        val poster = meta.optString("poster").takeIf { it.isNotBlank() && it != "null" }
        val type = meta.optString("type").ifBlank { defaultType }

        out += NextItem(
            id = id,
            badge = year,
            title = title,
            thumbnailUrl = poster,
            isCurrent = false,
            payload = mapOf(
                "imdbId" to id,
                "title" to title,
                "mediaType" to type
            )
        )
    }
    return out
}

private fun executeGet(urlStr: String): String? {
    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 2500
        readTimeout = 4000
        instanceFollowRedirects = true
    }
    return try {
        if (conn.responseCode !in 200..299) return null
        conn.inputStream.bufferedReader().use { it.readText() }
    } catch (_: Throwable) {
        null
    } finally {
        conn.disconnect()
    }
}

    private fun isValidTitle(text: String): Boolean {
        val ignored = listOf("IMDb", "See more", "Ver más", "Edit", "Editar", "Full cast", "User reviews")
        return text.length in 2..90 && ignored.none { text.equals(it, ignoreCase = true) }
    }

    private fun markCurrent(
        list: List<NextItem>,
        currentTt: String,
        currentEpisode: Int,
        isSeries: Boolean
    ): List<NextItem> {
        return list.map { item ->
            val active = if (isSeries) {
                item.id.endsWith(":$currentEpisode")
            } else {
                item.id == currentTt
            }
            item.copy(isCurrent = active)
        }
    }

    fun clear() {
        sessionCache.clear()
        client.dispatcher.cancelAll()
        scope.cancel()
    }
}
