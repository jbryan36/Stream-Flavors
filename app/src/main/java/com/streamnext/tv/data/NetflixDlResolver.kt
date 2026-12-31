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

class NetflixDlResolver(context: Context) {

    data class NetflixDlResolver(
        val imdbId: String,
        val type: String, // "movie" o "series"
        val title: String
    )
    
    private val appContext = context.applicationContext
    private val cache = appContext.getSharedPreferences("netflix_dl_cache", Context.MODE_PRIVATE)

    override fun canHandle(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        return scheme == "nflx" || host.contains("netflix")
    }

    override suspend fun resolve(rawUri: Uri): NetflixDlResolver? = withContext(Dispatchers.IO) {
        val full = rawUri.toString()
        val netflixId = Regex("""/(?:title|watch)/(\d+)""").find(full)?.groupValues?.getOrNull(1)
            ?: return@withContext null

        val cacheKey = "netflix:$netflixId"
        cache.getString(cacheKey, null)?.let { saved ->
            val o = JSONObject(saved)
            return@withContext NetflixDlResolver(o.getString("imdbId"), o.getString("type"), o.getString("title"))
        }

        val webUrl = okhttp3.HttpUrl.Builder()
            .scheme("https")
            .host("www.netflix.com")
            .addPathSegments("title/$netflixId")
            .build()
            .toString()
        val html = FlavorWebNetwork.fetchHtml(webUrl) ?: return@withContext null

        val rawTitle = Regex("""<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)
            ?: Regex("""<title>(.*?)</title>""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.getOrNull(1)
            ?: return@withContext null

        val cleanTitle = Html.fromHtml(rawTitle, Html.FROM_HTML_MODE_LEGACY).toString()
            .replace(Regex("""^(Watch|Ver)\s+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[-|•]\s*Netflix.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (cleanTitle.isBlank()) return@withContext null

        val isSeries = html.contains("\"@type\":\"TVSeries\"", ignoreCase = true)
        val config = WatchNextConfigReader.readConfig(appContext, "", "")
        val match = CatalogMatchResolver.resolveToImdb(config.tmdbKey, cleanTitle, if (isSeries) "series" else "movie", null)
            ?: return@withContext null

        val res = NetflixDlResolver(match.imdbId, match.mediaType, match.title)
        cache.edit().putString(cacheKey, JSONObject().apply {
            put("imdbId", res.imdbId); put("type", res.type); put("title", res.title)
        }.toString()).apply()
        res
    }
}
