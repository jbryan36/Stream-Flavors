package com.streamnext.tv.data

import android.content.Context
import android.net.Uri
import android.text.Html
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

class NetflixDlResolver(context: Context) {

    data class NetflixResolved(
        val imdbId: String,
        val type: String, // "movie" o "series"
        val title: String
    )

    private val appContext = context.applicationContext
    private val cache = appContext.getSharedPreferences("netflix_dl_cache", Context.MODE_PRIVATE)

    fun canHandle(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        return scheme == "nflx" || host.contains("netflix")
    }

    companion object {
        private const val TAG = "NetflixDlTrace"
    }

    suspend fun resolve(rawUri: Uri): NetflixResolved? = withContext(Dispatchers.IO) {
        Log.i(TAG, "1. RAW_URI recibido: $rawUri")

        val parsed = normalizeNetflixUri(rawUri)
        if (parsed == null) {
            Log.e(TAG, "2. ERROR: normalizeNetflixUri devolvió null para $rawUri")
            return@withContext null
        }
        Log.i(TAG, "2. EXTRAÍDO -> netflixId=${parsed.netflixId} | cacheKey=${parsed.cacheKey} | webUrl=${parsed.webUrl}")

        // 1. Consulta en índice local
        cache.getString(parsed.cacheKey, null)?.let { saved ->
            Log.i(TAG, "3. CACHE HIT (0 ms) -> $saved")
            return@withContext deserialize(saved)
        }

        // 2. Vía A: HTML directo de Netflix (igual que PrimeDlResolver)
        val html = FlavorWebNetwork.fetchHtml(parsed.webUrl)
        Log.d(TAG, "3A. Netflix HTML length=${html?.length ?: 0}")
        val directMeta = html?.let { extractNetflixMetadata(it) }
        Log.d(TAG, "3A. DirectMeta=$directMeta")

        // 3. Vía B (else): Búsqueda con palabra clave "netflix <id>" sin tocar FlavorWebNetwork
        val finalMeta = if (directMeta != null) {
            directMeta
        } else {
            val searchMeta = resolveViaNetflixSearch(parsed.netflixId)
            Log.d(TAG, "3B. SearchMeta (DuckDuckGo)=$searchMeta")
            searchMeta
        }

        if (finalMeta == null) {
            Log.e(TAG, "4. FALLO: No se pudo sacar título ni por Netflix directo ni por buscador (netflixId=${parsed.netflixId})")
            return@withContext null
        }

        Log.i(TAG, "4. TÍTULO LIMPIO -> title='${finalMeta.title}' year=${finalMeta.year} isSeries=${finalMeta.isSeries}")

        // 4. Lee la API key de TMDb desde WatchNextConfigReader y resuelve el ttXXXXXXX
        val config = WatchNextConfigReader.readConfig(
            context = appContext,
            fallbackTmdbKey = "",
            fallbackAddonUrl = ""
        )

        val hintType = if (finalMeta.isSeries) "series" else "movie"
        val match = CatalogMatchResolver.resolveToImdb(
            apiKey = config.tmdbKey,
            rawTitle = finalMeta.title,
            hintType = hintType,
            yearHint = finalMeta.year
        )

        if (match == null) {
            Log.e(TAG, "5. FALLO: No se encontró ttXXXXXXX para '${finalMeta.title}'")
            return@withContext null
        }

        val result = NetflixResolved(
            imdbId = match.imdbId,
            type = match.mediaType,
            title = match.title
        )

        cache.edit().putString(parsed.cacheKey, serialize(result)).apply()
        Log.i(TAG, "5. ÉXITO -> Guardado en caché: ${parsed.cacheKey} -> $result")
        result
    }

    private data class ParsedNetflixLink(
        val webUrl: String,
        val cacheKey: String,
        val netflixId: String
    )

    private data class NetflixHtmlMeta(
        val title: String,
        val year: String?,
        val isSeries: Boolean
    )


    private fun normalizeNetflixUri(uri: Uri): ParsedNetflixLink? {
        val full = uri.toString()

        val netflixId = Regex("""/(?:title|watch)/(\d+)""").find(full)?.groupValues?.getOrNull(1)
            ?: uri.getQueryParameter("movieid")?.takeIf { it.isNotBlank() && it.all(Char::isDigit) }
            ?: Regex("""(?:title|watch|movieid)[=/](\d+)""").find(full)?.groupValues?.getOrNull(1)
            ?: return null

        // /jp-en/title/ devuelve la ficha pública en inglés (ideal para TMDb) sin redirigir a la app
        val webUrl = Uri.Builder()
            .scheme("https")
            .authority("www.netflix.com")
            .appendPath("jp-en")
            .appendPath("title")
            .appendPath(netflixId)
            .appendQueryParameter("preventIntent", "true")
            .build()
            .toString()
        val cacheKey = "netflix:$netflixId"
        return ParsedNetflixLink(webUrl = webUrl, cacheKey = cacheKey, netflixId = netflixId)
    }

    private fun resolveViaNetflixSearch(netflixId: String): NetflixHtmlMeta? {
        return try {
            val encodedQuery = URLEncoder.encode("netflix $netflixId", "UTF-8")
            val ddgUrl = Uri.Builder()
                .scheme("https")
                .authority("https://duckduckgo.com")
                .appendPath("html")
                .appendPath("")
                .appendQueryParameter("q", "netflix $netflixId")
                .build()

            val request = Request.Builder()
                .url(ddgUrl.toString())
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9,ja;q=0.8")
                .build()

            val searchHtml = FlavorWebNetwork.webClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            } ?: return null

            val matches = Regex(
                """<a[^>]+class=["']result__a["'][^>]*>(.*?)</a>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            ).findAll(searchHtml)

            for (match in matches) {
                val rawSnippet = match.groupValues.getOrNull(1) ?: continue
                val decoded = Html.fromHtml(rawSnippet, Html.FROM_HTML_MODE_LEGACY).toString()

                if (decoded.equals("Netflix", ignoreCase = true) ||
                    decoded.contains("Sign In", ignoreCase = true) ||
                    decoded.contains("Watch TV Shows Online", ignoreCase = true)
                ) {
                    continue
                }

                val clean = cleanNetflixTitle(decoded)
                if (clean.isNotBlank()) {
                    val isSeries = decoded.contains("Season", ignoreCase = true) ||
                        decoded.contains("Temporada", ignoreCase = true) ||
                        decoded.contains("シーズン")
                    return NetflixHtmlMeta(title = clean, year = null, isSeries = isSeries)
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun extractNetflixMetadata(html: String): NetflixHtmlMeta? {
        val ldJsonMatch = Regex(
            """<script[^>]+type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        ).find(html)?.groupValues?.getOrNull(1)

        if (!ldJsonMatch.isNullOrBlank()) {
            try {
                val json = JSONObject(ldJsonMatch.trim())
                val ldName = json.optString("name").trim()
                val ldType = json.optString("@type")
                val dateCreated = json.optString("dateCreated").ifBlank { json.optString("datePublished") }
                val ldYear = Regex("""(\d{4})""").find(dateCreated)?.groupValues?.getOrNull(1)
                if (ldName.isNotBlank() && !ldName.equals("Netflix", ignoreCase = true)) {
                    val isSeries = ldType.equals("TVSeries", ignoreCase = true)
                    return NetflixHtmlMeta(title = cleanNetflixTitle(ldName), year = ldYear, isSeries = isSeries)
                }
            } catch (_: Exception) { }
        }

        val rawTitle = Regex(
            """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.getOrNull(1)
            ?: Regex("""<title>(.*?)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
            ?: return null

        val decoded = Html.fromHtml(rawTitle, Html.FROM_HTML_MODE_LEGACY).toString()
        if (decoded.equals("Netflix", ignoreCase = true) ||
            decoded.contains("Sign In", ignoreCase = true) ||
            decoded.contains("Iniciar sesión", ignoreCase = true) ||
            decoded.contains("ログイン")
        ) {
            return null
        }

        val cleanTitle = cleanNetflixTitle(decoded)
        if (cleanTitle.isBlank()) return null

        val year = Regex("""item-year["'][^>]*>(\d{4})<""").find(html)?.groupValues?.getOrNull(1)
        val isSeries = html.contains("\"@type\":\"TVSeries\"", ignoreCase = true) ||
            html.contains("content=\"video.tv_show\"", ignoreCase = true) ||
            html.contains("Season 1", ignoreCase = true) ||
            html.contains("Temporada 1", ignoreCase = true) ||
            html.contains("シーズン1")

        return NetflixHtmlMeta(title = cleanTitle, year = year, isSeries = isSeries)
    }

    private fun cleanNetflixTitle(raw: String): String {
        return raw
            .replace(Regex("""^(Watch|Ver|劇場版)\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""を観る(\s*\|.*)?$"""), "")
            .replace(Regex("""\s*\|\s*Netflix.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[-|•:]\s*Netflix.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private fun serialize(item: NetflixResolved): String =
        JSONObject().apply {
            put("imdbId", item.imdbId)
            put("type", item.type)
            put("title", item.title)
        }.toString()

    private fun deserialize(raw: String): NetflixResolved? = try {
        val o = JSONObject(raw)
        NetflixResolved(o.getString("imdbId"), o.getString("type"), o.getString("title"))
    } catch (_: Exception) {
        null
    }
}
