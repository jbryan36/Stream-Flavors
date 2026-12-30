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
import okhttp3.HttpUrl

class HuluDlResolver(context: Context) : FlavorDlResolver {
    private val appContext = context.applicationContext
    private val cache = appContext.getSharedPreferences("hulu_dl_cache", Context.MODE_PRIVATE)

    override fun canHandle(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        return scheme in listOf("hulu", "happyon") ||
            host.contains("hulu") ||
            host.contains("happyon")
    }

    override suspend fun resolve(rawUri: Uri): DlResolvedMedia? = withContext(Dispatchers.IO) {
        val path = rawUri.path.orEmpty()
        val huluId = path.substringAfterLast('/').takeIf { it.isNotBlank() } ?: return@withContext null

        val cacheKey = "hulu:$huluId"
        cache.getString(cacheKey, null)?.let { saved ->
            val o = JSONObject(saved)
            return@withContext DlResolvedMedia(o.getString("imdbId"), o.getString("type"), o.getString("title"))
        }

        val webUrl = if (rawUri.scheme.equals("hulu", ignoreCase = true)) {
            HttpUrl.Builder()
                .scheme("https")
                .host("www.hulu.jp")
                .addPathSegments(path.trimStart('/'))
                .build()
                .toString()
        } else {
            rawUri.toString()
        }

        val html = FlavorWebNetwork.fetchHtml(webUrl) ?: return@withContext null
        val rawTitle = Regex(
            """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.getOrNull(1)
            ?: Regex("""<title>(.*?)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
            ?: return@withContext null

        val cleanTitle = Html.fromHtml(rawTitle, Html.FROM_HTML_MODE_LEGACY).toString()
            .replace(Regex("""^(Watch|Ver)\s+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[(（](字幕版|吹替版|字幕／吹替)[)）]"""), "")
            .replace(Regex("""\s*[-|•]\s*Hulu.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (cleanTitle.isBlank()) return@withContext null

        val isSeries = html.contains("\"@type\":\"TVSeries\"", ignoreCase = true) ||
            path.contains("/series/", ignoreCase = true)

        val config = WatchNextConfigReader.readConfig(appContext, "", "")
        val match = CatalogMatchResolver.resolveToImdb(
            apiKey = config.tmdbKey,
            rawTitle = cleanTitle,
            hintType = if (isSeries) "series" else "movie",
            yearHint = null
        ) ?: return@withContext null

        val res = DlResolvedMedia(match.imdbId, match.mediaType, match.title)
        cache.edit().putString(cacheKey, JSONObject().apply {
            put("imdbId", res.imdbId)
            put("type", res.type)
            put("title", res.title)
        }.toString()).apply()
        res
    }
}
