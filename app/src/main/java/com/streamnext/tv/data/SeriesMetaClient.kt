package com.streamnext.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

object SeriesMetaClient {
    private val http = OkHttpClient()

    data class Episode(val season: Int, val episode: Int, val title: String)

    suspend fun episodes(imdbId: String): List<Episode> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://v3-cinemeta.strem.io/meta/series/$imdbId.json")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use emptyList<Episode>()
            val videos = JSONObject(resp.body?.string().orEmpty())
                .optJSONObject("meta")
                ?.optJSONArray("videos")
                ?: return@use emptyList<Episode>()
            (0 until videos.length()).mapNotNull { i ->
                val v = videos.optJSONObject(i) ?: return@mapNotNull null
                val s = v.optInt("season", 0)
                val e = v.optInt("episode", 0)
                if (s <= 0 || e <= 0) null
                else Episode(s, e, v.optString("title"))
            }
        }
    }
}
