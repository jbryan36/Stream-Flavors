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
import java.util.concurrent.TimeUnit

class SeriesNextEngine(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // Caché en memoria por serie + temporada
    private val seasonEpisodesCache = mutableMapOf<String, List<NextItem>>()
    // Caché del catálogo de series del addon
    private var seriesCatalogCache: List<NextItem>? = null
    // Caché extra para las demás pestañas por URL
    private val tabCatalogCache = mutableMapOf<String, List<NextItem>>()

    // ------------------------------------------------------------
    // 1. CATÁLOGO DE SERIES DEL ADDON (PRIMERO)
    // ------------------------------------------------------------
    // 1. Carga las pestañas disponibles del addon (Movies, Recién añadidas, Anime, etc.)
    fun loadCatalogTabs(onTabsReady: (List<CatalogTab>) -> Unit) {
        scope.launch {
            val config = WatchNextConfigReader.readConfig(
                context = appContext,
                fallbackTmdbKey = "",
                fallbackAddonUrl = ""
            )
            val tabs = AddonCatalogResolver.resolveCatalogTabs(config.addonUrl, "series")
            withContext(Dispatchers.Main) { onTabsReady(tabs) }
        }
    }

    // 2. Carga los ítems de cualquier pestaña de series elegida por el usuario
    fun loadTabItems(
        tabUrl: String,
        currentTt: String? = null,
        onReady: (List<NextItem>) -> Unit
    ) {
        tabCatalogCache[tabUrl]?.let { cached ->
            val marked = markCurrentSeries(cached, currentTt)
            scope.launch(Dispatchers.Main) { onReady(marked) }
            return
        }

        scope.launch {
            val items = parseCatalogFromUrl(tabUrl)
            if (items.isNotEmpty()) {
                tabCatalogCache[tabUrl] = items
                val marked = markCurrentSeries(items, currentTt)
                withContext(Dispatchers.Main) { onReady(marked) }
            } else {
                withContext(Dispatchers.Main) { onReady(emptyList()) }
            }
        }
    }

    // 3. Tu método original intacto (reutiliza parseCatalogFromUrl)
    fun loadSeriesCatalogFirst(
        currentTt: String? = null,
        onReady: (List<NextItem>) -> Unit
    ) {
        seriesCatalogCache?.let { cached ->
            val marked = markCurrentSeries(cached, currentTt)
            scope.launch(Dispatchers.Main) { onReady(marked) }
            return
        }

        scope.launch {
            val items = fetchAddonSeriesCatalog()
            if (items.isNotEmpty()) {
                seriesCatalogCache = items
                val marked = markCurrentSeries(items, currentTt)
                withContext(Dispatchers.Main) { onReady(marked) }
            } else {
                withContext(Dispatchers.Main) { onReady(emptyList()) }
            }
        }
    }

    private fun fetchAddonSeriesCatalog(): List<NextItem> {
        val config = WatchNextConfigReader.readConfig(
            context = appContext,
            fallbackTmdbKey = "",
            fallbackAddonUrl = ""
        )
        val url = AddonCatalogResolver.resolveCatalogUrl(config.addonUrl, "series")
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
                    badge = meta.optString("releaseInfo").take(4).ifBlank { "Serie" },
                    title = title,
                    thumbnailUrl = meta.optString("poster")
                        .takeIf { it.isNotBlank() && it != "null" },
                    isCurrent = false,
                    payload = mapOf(
                        "imdbId" to id,
                        "title" to title,
                        "mediaType" to "series"
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun markCurrentSeries(list: List<NextItem>, currentTt: String?): List<NextItem> {
        if (currentTt.isNullOrBlank()) return list
        val clean = currentTt.substringBefore(":")
        return list.map { it.copy(isCurrent = it.id == clean) }
    }

    // ------------------------------------------------------------
    // 2. EPISODIOS (lo que ya tenías)
    // ------------------------------------------------------------
    fun buildEpisodesEntryCard(
        imdbId: String,
        season: Int = 1,
        currentEpisode: Int = 1,
        seriesTitle: String = ""
    ): NextItem {
        val cleanTt = imdbId.trim().substringBefore(":")
        return NextItem(
            id = "episodes_card:$cleanTt:s$season",
            badge = "T$season · E$currentEpisode",
            title = if (seriesTitle.isNotBlank()) "Episodios · $seriesTitle" else "Episodios",
            thumbnailUrl = null,
            isCurrent = true,
            payload = mapOf(
                "kind" to "episodes_ondemand",
                "imdbId" to cleanTt,
                "season" to season,
                "episode" to currentEpisode
            )
        )
    }

    fun loadSeasonEpisodesOnDemand(
        imdbId: String,
        season: Int = 1,
        currentEpisode: Int = 1,
        onReady: (header: String, episodes: List<NextItem>) -> Unit
    ) {
        val cleanTt = imdbId.trim().substringBefore(":")
        if (!cleanTt.startsWith("tt")) return

        val cacheKey = "${cleanTt}_s$season"
        seasonEpisodesCache[cacheKey]?.let { cached ->
            val marked = markCurrentEpisode(cached, currentEpisode)
            scope.launch(Dispatchers.Main) {
                onReady("Temporada $season", marked)
            }
            return
        }

        scope.launch {
            val eps = fetchCinemetaEpisodes(cleanTt, season, currentEpisode)
            if (eps.isNotEmpty()) {
                seasonEpisodesCache[cacheKey] = eps
                withContext(Dispatchers.Main) {
                    onReady("Temporada $season", eps)
                }
            }
        }
    }

    // ------------------------------------------------------------
    // 3. LLAMADA UNIFICADA PARA SERIES
    //    (catálogo primero, luego episodios)
    // ------------------------------------------------------------
    fun loadForSeriesPlayback(
        imdbId: String,
        season: Int,
        currentEpisode: Int,
        onCatalog: (List<NextItem>) -> Unit,
        onEpisodes: (header: String, episodes: List<NextItem>) -> Unit
    ) {
        val cleanTt = imdbId.trim().substringBefore(":")

        // 1) Catálogo del addon (prioridad)
        loadSeriesCatalogFirst(currentTt = cleanTt, onReady = onCatalog)

        // 2) Episodios de la temporada actual
        loadSeasonEpisodesOnDemand(
            imdbId = cleanTt,
            season = season,
            currentEpisode = currentEpisode,
            onReady = onEpisodes
        )
    }

    private fun fetchCinemetaEpisodes(
        seriesTt: String,
        season: Int,
        currentEpisode: Int
    ): List<NextItem> {
        return try {
            val url = Uri.Builder()
                .scheme("https")
                .authority("v3-cinemeta.strem.io")
                .appendPath("meta")
                .appendPath("series")
                .appendPath("$seriesTt.json")
                .build()
                .toString()

            val body = executeGet(url) ?: return emptyList()
            val videos = JSONObject(body).optJSONObject("meta")?.optJSONArray("videos")
                ?: return emptyList()

            val list = mutableListOf<NextItem>()
            for (i in 0 until videos.length()) {
                val ep = videos.optJSONObject(i) ?: continue
                if (ep.optInt("season", -1) != season) continue

                val epNum = ep.optInt("episode", list.size + 1)
                val epTitle = ep.optString("title", "Episodio $epNum")
                val epId = ep.optString("id", "$seriesTt:$season:$epNum")
                val thumb = ep.optString("thumbnail", "")
                    .takeIf { it.isNotBlank() && it != "null" }

                list += NextItem(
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
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun markCurrentEpisode(list: List<NextItem>, currentEpisode: Int): List<NextItem> {
        return list.map { item ->
            val ep = (item.payload as? Map<*, *>)?.get("episode") as? Int
            val active = ep == currentEpisode || item.id.endsWith(":$currentEpisode")
            item.copy(isCurrent = active)
        }
    }

    private fun executeGet(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0")
            .build()
        return client.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.string() else null
        }
    }

    fun clear() {
        seasonEpisodesCache.clear()
        seriesCatalogCache = null
        client.dispatcher.cancelAll()
        scope.cancel()
    }
}
