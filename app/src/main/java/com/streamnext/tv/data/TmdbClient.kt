package com.streamnext.tv.data

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class TmdbClient(apiKey: String) {

    private val apiKey = apiKey.trim()

    fun tmdbIdFromImdb(imdbId: String): Long? {
        val cleanId = imdbId.trim()
        if (cleanId.isBlank()) return null
        val body = JSONObject(
            get("$API/find/${enc(cleanId)}?api_key=${enc(apiKey)}&external_source=imdb_id")
        )
        val tv = body.optJSONArray("tv_results") ?: return null
        val first = tv.optJSONObject(0) ?: return null
        return first.optLong("id").takeIf { it > 0 }
    }

    fun seriesEpisodes(tmdbId: Long): List<SeriesMetaClient.Episode> {
        val seasonsJson = JSONObject(get("$API/tv/$tmdbId?api_key=${enc(apiKey)}"))
        val seasons = seasonsJson.optJSONArray("seasons") ?: return emptyList()
        val out = mutableListOf<SeriesMetaClient.Episode>()
        for (i in 0 until seasons.length()) {
            val s = seasons.optJSONObject(i)?.optInt("season_number", 0) ?: continue
            if (s <= 0) continue
            val body = JSONObject(get("$API/tv/$tmdbId/season/$s?api_key=${enc(apiKey)}"))
            val eps = body.optJSONArray("episodes") ?: continue
            for (j in 0 until eps.length()) {
                val e = eps.optJSONObject(j) ?: continue
                out += SeriesMetaClient.Episode(
                    season = s,
                    episode = e.optInt("episode_number", 0),
                    title = e.optString("name")
                )
            }
        }
        return out.filter { it.episode > 0 }
    }

    private fun get(address: String): String {
        val conn = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 10000
        }
        try {
            val status = conn.responseCode
            if (status !in 200..299) throw IOException("TMDB HTTP $status")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        private const val API = "https://api.themoviedb.org/3"
    }
}
