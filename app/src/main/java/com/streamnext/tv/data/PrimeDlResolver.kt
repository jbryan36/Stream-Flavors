package com.streamnext.tv.data

import android.content.Context
import android.net.Uri
import com.streamnext.tv.ui.PlayerNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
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

        // 1. Consulta instantánea en índice local (0 ms)
        cache.getString(cacheKey, null)?.let { saved ->
            return@withContext deserialize(saved)
        }

        // 2. Descarga HTML ligero directamente desde watch.amazon.co.jp / https://amazon.com
        val html = fetchHtml(webUrl) ?: return@withContext null
        val (cleanTitle, isSeries) = extractTitleAndType(html) ?: return@withContext null

        // 3. Resolución a IMDb ID mediante Cinemeta
        val type = if (isSeries) "series" else "movie"
        val imdbId = searchCinemeta(cleanTitle, type) ?: return@withContext null

        val result = PrimeResolved(
            imdbId = imdbId,
            type = type,
            title = cleanTitle
        )

        // 4. Guarda en índice local para futuras aperturas instantáneas
        cache.edit().putString(cacheKey, serialize(result)).apply()
        result
    }

    private fun normalizeAmazonUri(uri: Uri): Pair<String, String>? {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path.orEmpty()
        val full = uri.toString()

        val watchDomain = if (host.endsWith(".co.jp")) {
            "https://watch.amazon.co.jp"
        } else {
            "https://amazon.com"
        }

        val gti = uri.getQueryParameter("gti")
            ?: Regex("""(amzn1\.dv\.gti\.[a-zA-Z0-9-]+)""").find(full)?.groupValues?.getOrNull(1)
        val asin = Regex("""/(?:detail|dp|gp/video/detail|watch)/([A-Z0-9]{10})""").find(path)?.groupValues?.getOrNull(1)

        val id = gti ?: asin
        val webUrl = when {
            scheme.startsWith("http") -> full // Usa la URL exacta de watch.amazon.co.jp que envió Google TV
            gti != null -> "$watchDomain/detail?gti=$gti"
            asin != null -> "$watchDomain/detail/$asin"
            else -> return null
        }

        val cacheKey = "prime:${id ?: path}"
        return webUrl to cacheKey
    }

    private fun fetchHtml(url: String): String? {
        return try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", PlayerNetwork.DEFAULT_USER_AGENT)
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()

            PlayerNetwork.addonClient.newCall(request).execute().use { res ->
                if (res.isSuccessful) res.body?.string() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractTitleAndType(html: String): Pair<String, Boolean>? {
        val ogTitle = Regex(
            """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.getOrNull(1)
            ?: Regex("""<title>(.*?)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
            ?: return null

        val cleanTitle = ogTitle
            .replace(Regex("""^(Watch|Ver|Amazon\.co\.jp:\s*|Amazon\.com:\s*)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[-|•:]\s*(Prime Video|Amazon\.com|Amazon\.co\.jp|Movies & TV).*$""", RegexOption.IGNORE_CASE), "")
            .trim()

        val isSeries = html.contains("TVSeries", ignoreCase = true) ||
            html.contains("""content="video.tv_show"""", ignoreCase = true)

        return if (cleanTitle.isNotBlank()) cleanTitle to isSeries else null
    }

    private fun searchCinemeta(title: String, type: String): String? {
        return try {
            val encoded = URLEncoder.encode(title, "UTF-8")
            val url = "https://strem.io"
            val request = Request.Builder().url(url).build()

            PlayerNetwork.addonClient.newCall(request).execute().use { res ->
                val body = res.body?.string() ?: return null
                val metas = JSONObject(body).optJSONArray("metas") ?: return null
                if (metas.length() > 0) {
                    metas.getJSONObject(0).optString("imdb_id").takeIf { it.startsWith("tt") }
                } else null
            }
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
