package com.streamnext.tv.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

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

    suspend fun resolve(rawUri: Uri): PrimeResolved? = withContext(Dispatchers.IO) {
        val (webUrl, cacheKey) = normalizeAmazonUri(rawUri) ?: return@withContext null

        // 1. Índice local (0 ms si ya se resolvió antes)
        cache.getString(cacheKey, null)?.let { saved ->
            return@withContext deserialize(saved)
        }

        // 2. Descarga HTML de Amazon usando FlavorWebNetwork
        val html = FlavorWebNetwork.fetchHtml(webUrl) ?: return@withContext null
        val meta = extractAmazonMetadata(html) ?: return@withContext null

        // 3. Resolución a IMDb ID mediante Cinemeta usando Título + Año
        val type = if (meta.isSeries) "series" else "movie"
        val imdbId = searchCinemeta(meta.title, type, meta.year) ?: return@withContext null

        val result = PrimeResolved(
            imdbId = imdbId,
            type = type,
            title = meta.title
        )

        // 4. Guarda en índice local para futuras aperturas instantáneas
        cache.edit().putString(cacheKey, serialize(result)).apply()
        result
    }

    private data class AmazonHtmlMeta(
        val title: String,
        val year: String?,
        val isSeries: Boolean
    )

    private fun normalizeAmazonUri(uri: Uri): Pair<String, String>? {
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
        return webUrl to cacheKey
    }

    private fun extractAmazonMetadata(html: String): AmazonHtmlMeta? {
        val rawTitle = Regex(
            """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.getOrNull(1)
            ?: Regex("""<title>(.*?)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
            ?: return null

        val cleanTitle = rawTitle
            .replace(Regex("""^(Watch|Ver|Amazon\.co\.jp:\s*|Amazon\.com:\s*)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""を観る\s*\|.*$"""), "")
            .replace(Regex("""\s*[(（](字幕版|吹替版|字幕／吹替|4K UHD|HD|Standard|Bonus X-Ray Edition)[)）]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[-|•:]\s*(Prime Video|Amazon\.com|Amazon\.co\.jp|Movies & TV).*$""", RegexOption.IGNORE_CASE), "")
            .trim()

        if (cleanTitle.isBlank()) return null

        val year = Regex("""IMDb\s+\d+(?:\.\d+)?/10\s+(\d{4})""").find(html)?.groupValues?.getOrNull(1)

        val isSeries = html.contains("TVSeries", ignoreCase = true) ||
            html.contains("""content="video.tv_show"""", ignoreCase = true) ||
            html.contains("Season 1", ignoreCase = true) ||
            html.contains("シーズン1")

        return AmazonHtmlMeta(title = cleanTitle, year = year, isSeries = isSeries)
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
