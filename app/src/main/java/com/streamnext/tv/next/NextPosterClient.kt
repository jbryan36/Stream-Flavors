package com.streamnext.tv.next

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

class NextPosterClient(
    private val apiKey: String,
    private val connectTimeoutMs: Int = 2500,
    private val readTimeoutMs: Int = 3500
) {
    private val cache = ConcurrentHashMap<String, String>()
    private val emptySentinel = ""

    fun resolvePoster(
        imdbId: String?,
        title: String,
        year: String?,
        mediaType: String
    ): String? {
        if (apiKey.isBlank()) return null

        val key = buildCacheKey(imdbId, title, year, mediaType)
        cache[key]?.let { cached ->
            return cached.takeIf { it.isNotEmpty() }
        }

        val resolved = if (!imdbId.isNullOrBlank() && imdbId.startsWith("tt")) {
            findByImdbId(imdbId, mediaType)
        } else {
            searchByTitle(title, year, mediaType)
        }

        cache[key] = resolved ?: emptySentinel
        return resolved
    }

    private fun findByImdbId(imdbId: String, mediaType: String): String? {
        val url = "https://api.themoviedb.org/3/find/${encode(imdbId)}" +
            "?api_key=${encode(apiKey)}&external_source=imdb_id"
        val body = getJson(url) ?: return null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null

        val preferTv = mediaType.equals("series", ignoreCase = true) ||
            mediaType.equals("tv", ignoreCase = true)

        val primary = if (preferTv) "tv_results" else "movie_results"
        val secondary = if (preferTv) "movie_results" else "tv_results"

        return extractBackdropOrPoster(root.optJSONArray(primary))
            ?: extractBackdropOrPoster(root.optJSONArray(secondary))
    }

    private fun searchByTitle(title: String, year: String?, mediaType: String): String? {
        if (title.isBlank()) return null
        val endpoint = if (
            mediaType.equals("series", ignoreCase = true) ||
            mediaType.equals("tv", ignoreCase = true)
        ) {
            "tv"
        } else {
            "movie"
        }

        val yearParam = year?.trim()?.takeIf { it.length >= 4 }?.take(4)?.let { cleanYear ->
            if (endpoint == "tv") "&first_air_date_year=${encode(cleanYear)}"
            else "&year=${encode(cleanYear)}"
        }.orEmpty()

        val url = "https://api.themoviedb.org/3/search/$endpoint" +
            "?api_key=${encode(apiKey)}&query=${encode(title.trim())}$yearParam"
        val body = getJson(url) ?: return null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null

        return extractBackdropOrPoster(root.optJSONArray("results"))
    }

    private fun extractBackdropOrPoster(results: JSONArray?): String? {
        if (results == null || results.length() == 0) return null
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val backdrop = item.optString("backdrop_path").takeIf {
                it.isNotBlank() && it != "null"
            }
            if (backdrop != null) {
                return "https://image.tmdb.org/t/p/w780$backdrop"
            }
            val poster = item.optString("poster_path").takeIf {
                it.isNotBlank() && it != "null"
            }
            if (poster != null) {
                return "https://image.tmdb.org/t/p/w342$poster"
            }
        }
        return null
    }

    private fun getJson(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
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

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    private fun buildCacheKey(
        imdbId: String?,
        title: String,
        year: String?,
        mediaType: String
    ): String = imdbId?.takeIf { it.startsWith("tt") }
        ?: "$mediaType|${title.trim().lowercase()}|${year.orEmpty().trim()}"

    fun clearCache() {
        cache.clear()
    }
}
