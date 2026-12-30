package com.streamnext.tv.data

import android.util.Log
import okhttp3.HttpUrl
import org.json.JSONObject
import java.util.Locale

object CatalogMatchResolver {

    private const val TAG = "PrimeDlTrace"

    data class CatalogMatch(
        val title: String,
        val imdbId: String,
        val mediaType: String // "movie" o "series"
    )

    suspend fun resolveToImdb(
        apiKey: String?,
        rawTitle: String,
        hintType: String? = null,
        yearHint: String? = null
    ): CatalogMatch? {
        val cleanTitle = rawTitle.trim()
        if (cleanTitle.isBlank()) return null

        // 1. Intentar primero con TMDb (si hay API key configurada)
        val key = apiKey?.trim().orEmpty()
        if (key.length >= 10) {
            val tmdbMatch = resolveViaTmdb(key, cleanTitle, hintType, yearHint)
            if (tmdbMatch != null) {
                Log.i(TAG, "TMDB OK -> title='${tmdbMatch.title}' imdb=${tmdbMatch.imdbId} type=${tmdbMatch.mediaType}")
                return tmdbMatch
            }
        }

        // 2. Respaldo automático en Cinemeta (no requiere API key)
        val cinemetaMatch = resolveViaCinemeta(cleanTitle, hintType, yearHint)
        if (cinemetaMatch != null) {
            Log.i(TAG, "Cinemeta OK -> title='${cinemetaMatch.title}' imdb=${cinemetaMatch.imdbId} type=${cinemetaMatch.mediaType}")
            return cinemetaMatch
        }

        return null
    }

    private suspend fun resolveViaTmdb(
        apiKey: String,
        cleanTitle: String,
        hintType: String?,
        yearHint: String?
    ): CatalogMatch? {
        return try {
            val searchUrl = HttpUrl.Builder()
                .scheme("https")
                .host("api.themoviedb.org")
                .addPathSegments("3/search/multi")
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("query", cleanTitle)
                .addQueryParameter("include_adult", "false")
                .build()
                .toString()

            val body = FlavorWebNetwork.fetchCatalogJson(searchUrl) ?: return null
            val results = JSONObject(body).optJSONArray("results") ?: return null
            if (results.length() == 0) return null

            var bestObj: JSONObject? = null
            var bestScore = Int.MIN_VALUE
            val normQuery = cleanTitle.lowercase(Locale.US).replace(Regex("""[^a-z0-9]+"""), " ").trim()

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val mediaType = item.optString("media_type", "")
                if (mediaType != "movie" && mediaType != "tv") continue

                val candidateTitle = if (mediaType == "movie") {
                    item.optString("title", "")
                } else {
                    item.optString("name", "")
                }.trim()
                val id = item.optLong("id", -1L)
                if (candidateTitle.isBlank() || id <= 0L) continue

                val dateStr = if (mediaType == "movie") {
                    item.optString("release_date", "")
                } else {
                    item.optString("first_air_date", "")
                }
                val year = if (dateStr.length >= 4) dateStr.substring(0, 4) else ""

                val normCand = candidateTitle.lowercase(Locale.US).replace(Regex("""[^a-z0-9]+"""), " ").trim()
                var score = when {
                    normCand == normQuery -> 1000
                    normCand.contains(normQuery) || normQuery.contains(normCand) -> 600
                    else -> 100
                }
                if (!hintType.isNullOrBlank()) {
                    val expected = if (hintType == "series") "tv" else "movie"
                    if (mediaType == expected) score += 250
                }
                if (!yearHint.isNullOrBlank() && year == yearHint) score += 200
                score += minOf(50, item.optDouble("popularity", 0.0).toInt())

                if (score > bestScore) {
                    bestScore = score
                    bestObj = item
                }
            }

            val chosen = bestObj ?: return null
            val tmdbMedia = chosen.optString("media_type", "movie")
            val tmdbNumericId = chosen.optLong("id", -1L).toString()

            val extUrl = HttpUrl.Builder()
                .scheme("https")
                .host("api.themoviedb.org")
                .addPathSegments("3/$tmdbMedia/$tmdbNumericId/external_ids")
                .addQueryParameter("api_key", apiKey)
                .build()
                .toString()

            val extBody = FlavorWebNetwork.fetchCatalogJson(extUrl) ?: return null
            val imdbId = JSONObject(extBody).optString("imdb_id", "").trim()
            if (!imdbId.matches(Regex("""tt\d+"""))) return null

            val streamType = if (tmdbMedia == "tv") "series" else "movie"
            val resolvedTitle = if (tmdbMedia == "movie") {
                chosen.optString("title", cleanTitle)
            } else {
                chosen.optString("name", cleanTitle)
            }.trim().ifBlank { cleanTitle }

            CatalogMatch(title = resolvedTitle, imdbId = imdbId, mediaType = streamType)
        } catch (e: Exception) {
            Log.e(TAG, "Error TMDB: ${e.message}")
            null
        }
    }

    private suspend fun resolveViaCinemeta(
        cleanTitle: String,
        hintType: String?,
        yearHint: String?
    ): CatalogMatch? {
        val types = if (hintType.equals("series", true) || hintType.equals("tv", true)) {
            listOf("series", "movie")
        } else {
            listOf("movie", "series")
        }

        for (type in types) {
            try {
                val cinemetaUrl = HttpUrl.Builder()
                    .scheme("https")
                    .host("v3-cinemeta.strem.io")
                    .addPathSegments("catalog/$type/top")
                    .addPathSegment("search=$cleanTitle.json")
                    .build()
                    .toString()

                val body = FlavorWebNetwork.fetchCatalogJson(cinemetaUrl) ?: continue
                val metas = JSONObject(body).optJSONArray("metas") ?: continue

                if (!yearHint.isNullOrBlank()) {
                    for (i in 0 until metas.length()) {
                        val item = metas.optJSONObject(i) ?: continue
                        val imdb = item.optString("imdb_id").ifBlank { item.optString("id") }.trim()
                        val releaseInfo = item.optString("releaseInfo", "")
                        if (imdb.matches(Regex("""tt\d+""")) && releaseInfo.contains(yearHint)) {
                            val name = item.optString("name", cleanTitle).trim().ifBlank { cleanTitle }
                            return CatalogMatch(title = name, imdbId = imdb, mediaType = type)
                        }
                    }
                }

                for (i in 0 until metas.length()) {
                    val item = metas.optJSONObject(i) ?: continue
                    val imdb = item.optString("imdb_id").ifBlank { item.optString("id") }.trim()
                    if (imdb.matches(Regex("""tt\d+"""))) {
                        val name = item.optString("name", cleanTitle).trim().ifBlank { cleanTitle }
                        return CatalogMatch(title = name, imdbId = imdb, mediaType = type)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error Cinemeta ($type): ${e.message}")
            }
        }
        return null
    }
}
