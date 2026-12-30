package com.streamnext.tv.data

import android.content.Context
import android.net.Uri
import android.text.Html
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import android.util.Log

class PrimeDlResolver(context: Context) {

    data class PrimeResolved(
        val imdbId: String,
        val type: String, // "movie" o "series"
        val title: String
    )

    private val cache = context.getSharedPreferences("prime_dl_cache", Context.MODE_PRIVATE)

    fun canHandle(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        return scheme in listOf("primevideo", "amzn") || host.contains("amazon")
    }

    companion object {
        private const val TAG = "PrimeDlTrace"
    }
    
    suspend fun resolve(rawUri: Uri): PrimeResolved? = withContext(Dispatchers.IO) {
        val parsed = normalizeAmazonUri(rawUri) ?: return@withContext null
        Log.i(TAG, "1. RAW_URI recibido: $rawUri")

        // 1. Consulta instantánea en índice local (0 ms si ya se resolvió antes)
        cache.getString(parsed.cacheKey, null)?.let { saved ->
            return@withContext deserialize(saved)
        }

        // 2. Vía A: Intenta extraer directo del HTML de Amazon
        val directMeta = FlavorWebNetwork.fetchHtml(parsed.webUrl)
            ?.let { extractAmazonMetadata(it) }

        // 3. Vía B (Respaldo libre): Si Amazon bloqueó OkHttp, busca el ID en DuckDuckGo HTML
        val finalMeta = directMeta
            ?: parsed.rawId?.let { resolveViaFreeSearch(it) }
            ?: return@withContext null

        // 4. Resolución a IMDb ID mediante Cinemeta
        val type = if (finalMeta.isSeries) "series" else "movie"
        val imdbId = searchCinemeta(finalMeta.title, type, finalMeta.year) ?: return@withContext null

        val result = PrimeResolved(
            imdbId = imdbId,
            type = type,
            title = finalMeta.title
        )

        // 5. Guarda en índice local para futuras aperturas instantáneas
        cache.edit().putString(parsed.cacheKey, serialize(result)).apply()
        result

    //suspend fun resolve(rawUri: Uri): PrimeResolved? = withContext(Dispatchers.IO) {
        //Log.i(TAG, "1. RAW_URI recibido: $rawUri")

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
        // ... sigue tu búsqueda en TMDb / Cinemeta y guardado en caché ...
    }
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
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path.orEmpty()
        val full = uri.toString()

        val baseDomain = if (host.endsWith(".co.jp")) {
            "https://amazon.co.jp"
        } else {
            "https://amazon.com"
        }

        val gti = uri.getQueryParameter("gti")
            ?: Regex("""(amzn1\.dv\.gti\.[a-zA-Z0-9-]+)""").find(full)?.groupValues?.getOrNull(1)
        val asin = Regex("""/(?:detail|dp|gp/video/detail|watch)/([A-Z0-9]{10})""").find(path)?.groupValues?.getOrNull(1)

        val id = gti ?: asin
        val webUrl = when {
            scheme.startsWith("http") -> full
            gti != null -> "$baseDomain/gp/video/detail?gti=$gti"
            asin != null -> "$baseDomain/gp/video/detail/$asin"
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
        val rawTitle = Regex(
            """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.getOrNull(1)
            ?: Regex("""<title>(.*?)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
            ?: return null

        val decoded = Html.fromHtml(rawTitle, Html.FROM_HTML_MODE_LEGACY).toString()
        val cleanTitle = cleanAmazonTitle(decoded)
        if (cleanTitle.isBlank()) return null

        val year = Regex("""IMDb\s+\d+(?:\.\d+)?/10\s+(\d{4})""").find(html)?.groupValues?.getOrNull(1)
        val isSeries = html.contains("TVSeries", ignoreCase = true) ||
            html.contains("""content="video.tv_show"""", ignoreCase = true) ||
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
