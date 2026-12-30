package com.streamnext.tv.data

import android.content.Context
import android.net.Uri
import android.text.Html
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import android.util.Log

class PrimeDlResolver(context: Context) : FlavorDlResolver {

    data class DlResolvedMedia(
        val imdbId: String,
        val type: String, // "movie" o "series"
        val title: String
    )
    
    private val appContext = context.applicationContext
    private val cache = context.getSharedPreferences("prime_dl_cache", Context.MODE_PRIVATE)

    fun canHandle(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        return scheme in listOf("primevideo", "amzn") || host.contains("amazon")
    }

    companion object {
        private const val TAG = "PrimeDlTrace"
    }
    
    suspend fun resolve(rawUri: Uri): DlResolvedMedia? = withContext(Dispatchers.IO) {
        Log.i(TAG, "1. RAW_URI recibido: $rawUri")

        val parsed = normalizeAmazonUri(rawUri)
        if (parsed == null) {
            Log.e(TAG, "2. ERROR: normalizeAmazonUri devolvió null para $rawUri")
            return@withContext null
        }
        Log.i(TAG, "2. EXTRAÍDO -> rawId=${parsed.rawId} | cacheKey=${parsed.cacheKey} | webUrl=${parsed.webUrl}")

        // 1. Consulta en índice local
        cache.getString(parsed.cacheKey, null)?.let { saved ->
            Log.i(TAG, "3. CACHE HIT (0 ms) -> $saved")
            return@withContext deserialize(saved)
        }

        // 2. Vía A: HTML directo de Amazon
        val html = FlavorWebNetwork.fetchHtml(parsed.webUrl)
        Log.d(TAG, "3A. Amazon HTML length=${html?.length ?: 0}")
        val directMeta = html?.let { extractAmazonMetadata(it) }
        Log.d(TAG, "3A. DirectMeta=$directMeta")

        // 3. Vía B: Buscador libre (DuckDuckGo HTML)
        val finalMeta = if (directMeta != null) {
            directMeta
        } else {
            val searchMeta = parsed.rawId?.let { resolveViaFreeSearch(it) }
            Log.d(TAG, "3B. SearchMeta (DuckDuckGo)=$searchMeta")
            searchMeta
        }

        if (finalMeta == null) {
            Log.e(TAG, "4. FALLO: No se pudo sacar título ni por Amazon directo ni por buscador (rawId=${parsed.rawId})")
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

        val result = DlResolvedMedia(
            imdbId = match.imdbId,
            type = match.mediaType,
            title = match.title
        )

        cache.edit().putString(parsed.cacheKey, serialize(result)).apply()
        Log.i(TAG, "5. ÉXITO -> Guardado en caché: ${parsed.cacheKey} -> $result")
        result
    }

    private data class ParsedAmazonLink(
        val webUrl: String,
        val cacheKey: String,
        val rawId: String?
    )

    private data class AmazonHtmlMeta(
        val title: String,
        val year: String?,
        val isSeries: Boolean
    )

    private fun normalizeAmazonUri(uri: Uri): ParsedAmazonLink? {
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path.orEmpty()
        val full = uri.toString()

        val isJapan = host.endsWith(".co.jp")
        val watchDomain = if (isJapan) "https://watch.amazon.co.jp" else "https://amazon.com"
        val amazonDomain = if (isJapan) "https://www.amazon.co.jp" else "https://amazon.com"

        val gti = uri.getQueryParameter("gti")
            ?: Regex("""(amzn1\.dv\.gti\.[a-zA-Z0-9-]+)""").find(full)?.groupValues?.getOrNull(1)
        val asin = Regex("""/(?:detail|dp|gp/video/detail|watch)/([A-Z0-9]{10})""").find(path)?.groupValues?.getOrNull(1)

        val id = gti ?: asin

        // IMPORTANTE: Nunca usar /watch?gti=... porque pide login.
        // Siempre transformar a /detail?gti=... (ficha pública)
        val webUrl = when {
            gti != null -> "$watchDomain/detail?gti=$gti"
            asin != null -> "$amazonDomain/gp/video/detail/$asin"
            else -> return null
        }

        val cacheKey = "prime:${id ?: path}"
        return ParsedAmazonLink(webUrl = webUrl, cacheKey = cacheKey, rawId = id)
    }

    private suspend fun resolveViaFreeSearch(id: String): AmazonHtmlMeta? {
        val searchHtml = FlavorWebNetwork.searchFreeWeb("prime video $id") ?: return null
        val snippetTitle = Regex(
            """<a[^>]+class=["']result__a["'][^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        ).find(searchHtml)?.groupValues?.getOrNull(1) ?: return null

        val decoded = Html.fromHtml(snippetTitle, Html.FROM_HTML_MODE_LEGACY).toString()
        val clean = cleanAmazonTitle(decoded)
        if (clean.isBlank()) return null

        val isSeries = decoded.contains("Season", ignoreCase = true) || decoded.contains("シーズン")
        return AmazonHtmlMeta(title = clean, year = null, isSeries = isSeries)
    }

    private fun extractAmazonMetadata(html: String): AmazonHtmlMeta? {
        // 1. Intentar primero desde JSON-LD (el más limpio y exacto en watch.amazon.co.jp/detail)
        val ldJsonMatch = Regex(
            """<script[^>]+type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        ).find(html)?.groupValues?.getOrNull(1)

        if (!ldJsonMatch.isNullOrBlank()) {
            try {
                val json = JSONObject(ldJsonMatch.trim())
                val ldName = json.optString("name").trim()
                val ldType = json.optString("@type")
                val datePublished = json.optString("datePublished")
                val ldYear = Regex("""(\d{4})""").find(datePublished)?.groupValues?.getOrNull(1)
                if (ldName.isNotBlank() && !ldName.contains("Prime Video", ignoreCase = true)) {
                    val isSeries = ldType.equals("TVSeries", ignoreCase = true)
                    return AmazonHtmlMeta(title = cleanAmazonTitle(ldName), year = ldYear, isSeries = isSeries)
                }
            } catch (_: Exception) { }
        }

        // 2. Fallback: og:title o <title> (ignorando la página genérica de login/app)
        val rawTitle = Regex(
            """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.getOrNull(1)
            ?: Regex("""<title>(.*?)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
            ?: return null

        val decoded = Html.fromHtml(rawTitle, Html.FROM_HTML_MODE_LEGACY).toString()
        if (decoded.contains("アプリを入手する") || decoded.contains("Get the app", ignoreCase = true)) {
            return null // Es la página de bloqueo/login, no una ficha válida
        }

        val cleanTitle = cleanAmazonTitle(decoded)
        if (cleanTitle.isBlank()) return null

        val year = Regex("""IMDb\s+\d+(?:\.\d+)?/10\s+(\d{4})""").find(html)?.groupValues?.getOrNull(1)
        val isSeries = html.contains("\"@type\":\"TVSeries\"", ignoreCase = true)  ||
            html.contains("\"entityType\":\"TV Show\"", ignoreCase = true) ||
            html.contains("content=\"video.tv_show\"", ignoreCase = true) ||
            html.contains("Season 1", ignoreCase = true) ||
            html.contains("シーズン1")

        return AmazonHtmlMeta(title = cleanTitle, year = year, isSeries = isSeries)
    }
    
    private fun cleanAmazonTitle(raw: String): String {
        return raw
            .replace(Regex("""^(Watch|Ver|Amazon\.co\.jp:\s*|Amazon\.com:\s*)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""を観る\s*\|.*$"""), "")
            .replace(Regex("""\s*[(（](字幕版|吹替版|字幕／吹替|4K UHD|HD|Standard|Bonus X-Ray Edition)[)）]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[-|•:]\s*(Prime Video|Amazon\.com|Amazon\.co\.jp|Movies & TV).*$""", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private suspend fun searchCinemeta(title: String, type: String, expectedYear: String?): String? {
        val encoded = URLEncoder.encode(title, "UTF-8")
        val url = "https://strem.io"
        val body = FlavorWebNetwork.fetchCatalogJson(url) ?: return null

        return try {
            val metas = JSONObject(body).optJSONArray("metas") ?: return null
            if (metas.length() == 0) return null

            if (!expectedYear.isNullOrBlank()) {
                for (i in 0 until metas.length()) {
                    val item = metas.getJSONObject(i)
                    val releaseInfo = item.optString("releaseInfo")
                    val imdb = item.optString("imdb_id")
                    if (imdb.startsWith("tt") && releaseInfo.contains(expectedYear)) {
                        return imdb
                    }
                }
            }
            metas.getJSONObject(0).optString("imdb_id").takeIf { it.startsWith("tt") }
        } catch (_: Exception) {
            null
        }
    }

    private fun serialize(item: PrimeResolved): String =
        JSONObject().apply {
            put("imdbId", item.imdbId)
            put("type", item.type)
            put("title", item.title)
        }.toString()

    private fun deserialize(raw: String): PrimeResolved? = try {
        val o = JSONObject(raw)
        PrimeResolved(o.getString("imdbId"), o.getString("type"), o.getString("title"))
    } catch (_: Exception) {
        null
    }
}
