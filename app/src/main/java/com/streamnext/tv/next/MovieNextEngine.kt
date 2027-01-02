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
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

class MovieNextEngine(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // Caché del catálogo maestro (lo que ya tienes)
    private var moviesCatalogCache: List<NextItem>? = null
    // Caché extra para las demás pestañas por URL
    private val tabCatalogCache = mutableMapOf<String, List<NextItem>>()
    // Caché de sagas por tt
    private val sagaCache = mutableMapOf<String, List<NextItem>>()

    // ------------------------------------------------------------
    // 1. CATÁLOGO MAESTRO DE PELÍCULAS DEL ADDON (PRIMERO)
    // ------------------------------------------------------------
     // 1. Carga las pestañas disponibles del addon (Movies, Recién añadidas, Anime, etc.)
    fun loadCatalogTabs(onTabsReady: (List<CatalogTab>) -> Unit) {
        scope.launch {
            val config = WatchNextConfigReader.readConfig(
                context = appContext,
                fallbackTmdbKey = "",
                fallbackAddonUrl = ""
            )
            val tabs = AddonCatalogResolver.resolveCatalogTabs(config.addonUrl, "movie")
            withContext(Dispatchers.Main) { onTabsReady(tabs) }
        }
    }

    // 2. Carga los ítems de cualquier pestaña elegida por el usuario
    fun loadTabItems(
        tabUrl: String,
        currentTt: String? = null,
        onReady: (List<NextItem>) -> Unit
    ) {
        tabCatalogCache[tabUrl]?.let { cached ->
            val marked = markCurrentMovie(cached, currentTt)
            scope.launch(Dispatchers.Main) { onReady(marked) }
            return
        }

        scope.launch {
            val items = parseCatalogFromUrl(tabUrl)
            if (items.isNotEmpty()) {
                tabCatalogCache[tabUrl] = items
                val marked = markCurrentMovie(items, currentTt)
                withContext(Dispatchers.Main) { onReady(marked) }
            } else {
                withContext(Dispatchers.Main) { onReady(emptyList()) }
            }
        }
    }

    // 3. Tu método original intacto (reutiliza parseCatalogFromUrl)
    fun loadMoviesCatalogFirst(
        currentTt: String? = null,
        onReady: (List<NextItem>) -> Unit
    ) {
        moviesCatalogCache?.let { cached ->
            val marked = markCurrentMovie(cached, currentTt)
            scope.launch(Dispatchers.Main) { onReady(marked) }
            return
        }

        scope.launch {
            val items = fetchAddonMoviesCatalog()
            if (items.isNotEmpty()) {
                moviesCatalogCache = items
                val marked = markCurrentMovie(items, currentTt)
                withContext(Dispatchers.Main) { onReady(marked) }
            } else {
                withContext(Dispatchers.Main) { onReady(emptyList()) }
            }
        }
    }

    private fun fetchAddonMoviesCatalog(): List<NextItem> {
        val config = WatchNextConfigReader.readConfig(
            context = appContext,
            fallbackTmdbKey = "",
            fallbackAddonUrl = ""
        )
        val url = AddonCatalogResolver.resolveCatalogUrl(config.addonUrl, "movie")
            ?: return emptyList()
        return parseCatalogFromUrl(url)
    }

    private fun parseCatalogFromUrl(url: String): List<NextItem> {
        return try {
            val body = executeGet(url) ?: return emptyList()
            val metas = JSONObject(body).optJSONArray("metas") ?: return emptyList()

            val out = mutableListOf<NextItem>()
            val limit = minOf(metas.length(), 50)
            for (i in 0 until limit) {
                val meta = metas.optJSONObject(i) ?: continue
                val id = meta.optString("id").trim()
                val title = meta.optString("name").trim()
                if (id.isBlank() || title.isBlank()) continue

                out += NextItem(
                    id = id,
                    badge = meta.optString("releaseInfo").take(4).ifBlank { "Película" },
                    title = title,
                    thumbnailUrl = meta.optString("poster")
                        .takeIf { it.isNotBlank() && it != "null" },
                    isCurrent = false,
                    payload = mapOf(
                        "imdbId" to id,
                        "title" to title,
                        "mediaType" to "movie"
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun markCurrentMovie(list: List<NextItem>, currentTt: String?): List<NextItem> {
        if (currentTt.isNullOrBlank()) return list
        val clean = currentTt.substringBefore(":")
        return list.map { it.copy(isCurrent = it.id == clean) }
    }

    // ------------------------------------------------------------
    // 2. SAGA / SECUELAS / PRECUELAS (TMDB) + FALLBACK SIMILARES
    // ------------------------------------------------------------
    fun loadSagaOrRelated(
        currentTt: String,
        rawTitle: String,
        onReady: (header: String, items: List<NextItem>) -> Unit
    ) {
        sagaCache[currentTt]?.let { cached ->
            scope.launch(Dispatchers.Main) {
                onReady("Más de esta saga", cached)
            }
            return
        }

        scope.launch {
            val tmdbKey = readTmdbKeyFromWatchNext()
            val result = if (tmdbKey.isNotBlank()) {
                fetchTmdbCollectionByTt(currentTt, tmdbKey)
                    .ifEmpty { fetchTmdbSimilarByTt(currentTt, tmdbKey) }
            } else {
                emptyList()
            }.ifEmpty {
                fetchImdbConnectionsByTt(currentTt, rawTitle)
            }

            if (result.isNotEmpty()) {
                sagaCache[currentTt] = result
                val header = if (result.any { it.badge == "Relacionada" }) {
                    "Relacionadas"
                } else {
                    "Más de esta saga"
                }
                withContext(Dispatchers.Main) { onReady(header, result) }
            }
        }
    }

    private fun fetchTmdbCollectionByTt(currentTt: String, apiKey: String): List<NextItem> {
        return try {
            val findUrl = Uri.Builder()
                .scheme("https")
                .authority("api.themoviedb.org")
                .appendPath("3").appendPath("find").appendPath(currentTt)
                .appendQueryParameter("api_key", apiKey)
                .appendQueryParameter("external_source", "imdb_id")
                .build().toString()

            val findJson = executeGet(findUrl) ?: return emptyList()
            val movieResults = JSONObject(findJson).optJSONArray("movie_results") ?: return emptyList()
            if (movieResults.length() == 0) return emptyList()
            val tmdbMovieId = movieResults.getJSONObject(0).optInt("id", -1)
            if (tmdbMovieId == -1) return emptyList()

            val detailUrl = Uri.Builder()
                .scheme("https")
                .authority("api.themoviedb.org")
                .appendPath("3").appendPath("movie").appendPath(tmdbMovieId.toString())
                .appendQueryParameter("api_key", apiKey)
                .appendQueryParameter("language", "es-ES")
                .build().toString()

            val detailJson = executeGet(detailUrl) ?: return emptyList()
            val collectionId = JSONObject(detailJson)
                .optJSONObject("belongs_to_collection")
                ?.optInt("id", -1) ?: -1
            if (collectionId == -1) return emptyList()

            val colUrl = Uri.Builder()
                .scheme("https")
                .authority("api.themoviedb.org")
                .appendPath("3").appendPath("collection").appendPath(collectionId.toString())
                .appendQueryParameter("api_key", apiKey)
                .appendQueryParameter("language", "es-ES")
                .build().toString()

            val colJson = executeGet(colUrl) ?: return emptyList()
            val parts = JSONObject(colJson).optJSONArray("parts") ?: return emptyList()

            val sortedParts = (0 until parts.length()).map { parts.getJSONObject(it) }
                .sortedBy { it.optString("release_date", "9999-99-99") }

            val items = mutableListOf<NextItem>()
            for (part in sortedParts) {
                val partTmdbId = part.optInt("id", -1)
                val partTitle = part.optString("title", "")
                val year = part.optString("release_date", "").take(4).ifBlank { "Saga" }
                val posterPath = part.optString("poster_path", "")
                val poster = if (posterPath.isNotBlank() && posterPath != "null") {
                    "https://image.tmdb.org/t/p/w500$posterPath"
                } else null

                val extUrl = Uri.Builder()
                    .scheme("https")
                    .authority("api.themoviedb.org")
                    .appendPath("3").appendPath("movie").appendPath(partTmdbId.toString())
                    .appendQueryParameter("api_key", apiKey)
                    .build().toString()

                val extJson = executeGet(extUrl) ?: continue
                val partTt = JSONObject(extJson).optString("imdb_id", "")

                if (partTt.startsWith("tt") && partTitle.isNotBlank()) {
                    items += NextItem(
                        id = partTt,
                        badge = year,
                        title = partTitle,
                        thumbnailUrl = poster,
                        isCurrent = (partTt == currentTt),
                        payload = mapOf(
                            "imdbId" to partTt,
                            "title" to partTitle,
                            "mediaType" to "movie"
                        )
                    )
                }
            }
            if (items.size > 1) items else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchTmdbSimilarByTt(currentTt: String, apiKey: String): List<NextItem> {
        return try {
            val findUrl = Uri.Builder()
                .scheme("https")
                .authority("api.themoviedb.org")
                .appendPath("3").appendPath("find").appendPath(currentTt)
                .appendQueryParameter("api_key", apiKey)
                .appendQueryParameter("external_source", "imdb_id")
                .build().toString()

            val findJson = executeGet(findUrl) ?: return emptyList()
            val movieResults = JSONObject(findJson).optJSONArray("movie_results") ?: return emptyList()
            if (movieResults.length() == 0) return emptyList()
            val tmdbMovieId = movieResults.getJSONObject(0).optInt("id", -1)
            if (tmdbMovieId == -1) return emptyList()

            val similarUrl = Uri.Builder()
                .scheme("https")
                .authority("api.themoviedb.org")
                .appendPath("3").appendPath("movie").appendPath(tmdbMovieId.toString())
                .appendPath("similar")
                .appendQueryParameter("api_key", apiKey)
                .appendQueryParameter("language", "es-ES")
                .build().toString()

            val similarJson = executeGet(similarUrl) ?: return emptyList()
            val results = JSONObject(similarJson).optJSONArray("results") ?: return emptyList()

            val items = mutableListOf<NextItem>()
            val limit = minOf(results.length(), 12)
            for (i in 0 until limit) {
                val r = results.optJSONObject(i) ?: continue
                val rTmdbId = r.optInt("id", -1)
                if (rTmdbId == -1) continue
                val title = r.optString("title", "")
                if (title.isBlank()) continue
                val year = r.optString("release_date", "").take(4).ifBlank { "Similar" }
                val posterPath = r.optString("poster_path", "")
                val poster = if (posterPath.isNotBlank() && posterPath != "null") {
                    "https://image.tmdb.org/t/p/w500$posterPath"
                } else null

                // resolver tt
                val extUrl = Uri.Builder()
                    .scheme("https")
                    .authority("api.themoviedb.org")
                    .appendPath("3").appendPath("movie").appendPath(rTmdbId.toString())
                    .appendQueryParameter("api_key", apiKey)
                    .build().toString()
                val extJson = executeGet(extUrl) ?: continue
                val tt = JSONObject(extJson).optString("imdb_id", "")
                if (!tt.startsWith("tt")) continue

                items += NextItem(
                    id = tt,
                    badge = year,
                    title = title,
                    thumbnailUrl = poster,
                    isCurrent = (tt == currentTt),
                    payload = mapOf(
                        "imdbId" to tt,
                        "title" to title,
                        "mediaType" to "movie"
                    )
                )
            }
            items
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchImdbConnectionsByTt(currentTt: String, rawTitle: String): List<NextItem> {
        return try {
            val imdbUrl = "https://www.imdb.com/title/$currentTt/"
            val req = Request.Builder()
                .url(imdbUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val html = resp.body?.string() ?: return emptyList()

                val linkRegex = Regex("""href="/title/(tt\d+)/[^"]*"[^>]*>([^<]{2,100})</a>""", RegexOption.IGNORE_CASE)

                val seen = linkedMapOf<String, NextItem>()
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

    // ------------------------------------------------------------
    // 3. LLAMADA UNIFICADA PARA PELÍCULAS (catálogo primero, luego saga)
    // ------------------------------------------------------------
    fun loadForMoviePlayback(
        imdbId: String,
        rawTitle: String,
        onCatalog: (List<NextItem>) -> Unit,
        onRelated: (header: String, items: List<NextItem>) -> Unit
    ) {
        val cleanTt = imdbId.trim().substringBefore(":")
        loadMoviesCatalogFirst(currentTt = cleanTt, onReady = onCatalog)
        if (cleanTt.startsWith("tt")) {
            loadSagaOrRelated(currentTt = cleanTt, rawTitle = rawTitle, onReady = onRelated)
        }
    }

    // ------------------------------------------------------------
    // UTILIDADES
    // ------------------------------------------------------------
    private fun readTmdbKeyFromWatchNext(): String {
        return try {
            val uri = Uri.parse("content://com.ytwatchnext.tv.player/config")
            appContext.contentResolver.query(uri, arrayOf("tmdb_key"), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex("tmdb_key")
                    if (idx >= 0) c.getString(idx).orEmpty().trim() else ""
                } else ""
            }.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun isValidTitle(text: String): Boolean {
        val ignored = listOf("IMDb", "See more", "Ver más", "Edit", "Editar", "Full cast", "User reviews")
        return text.length in 2..90 && ignored.none { text.equals(it, ignoreCase = true) }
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

    fun clear() {
        moviesCatalogCache = null
        sagaCache.clear()
        client.dispatcher.cancelAll()
        scope.cancel()
    }
}
