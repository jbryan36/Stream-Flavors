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
        // Limpiar sufijos de temporada en japonés o inglés (ej. "犬夜叉　第2期" -> "犬夜叉")
        val baseTitle = stripSeasonSuffix(rawTitle)
        if (baseTitle.isBlank()) return null

        val isJapanese = containsJapanese(baseTitle)
        var searchTitle = baseTitle

        // Si viene en japonés, intentar obtener primero el título oficial en inglés vía Jikan (MAL)
        if (isJapanese) {
            val englishAnimeTitle = resolveJapaneseViaJikan(baseTitle, hintType)
            if (!englishAnimeTitle.isNullOrBlank()) {
                Log.i(TAG, "Jikan OK -> '$baseTitle' => '$englishAnimeTitle'")
                searchTitle = englishAnimeTitle
            }
        }

        // 1. Intentar primero con TMDb (si hay API key configurada)
        val key = apiKey?.trim().orEmpty()
        if (key.length >= 10) {
            val tmdbLang = if (containsJapanese(searchTitle)) "ja-JP" else "en-US"
            val tmdbMatch = resolveViaTmdb(key, searchTitle, hintType, yearHint, tmdbLang)
            if (tmdbMatch != null) {
                Log.i(TAG, "TMDB OK -> title='${tmdbMatch.title}' imdb=${tmdbMatch.imdbId} type=${tmdbMatch.mediaType}")
                return tmdbMatch
            }
        }

        // 2. Respaldo automático en Cinemeta (solo si ya está en alfabeto latino; Cinemeta no indexa kanji)
        if (!containsJapanese(searchTitle)) {
            val cinemetaMatch = resolveViaCinemeta(searchTitle, hintType, yearHint)
            if (cinemetaMatch != null) {
                Log.i(TAG, "Cinemeta OK -> title='${cinemetaMatch.title}' imdb=${cinemetaMatch.imdbId} type=${cinemetaMatch.mediaType}")
                return cinemetaMatch
            }
        } else {
            Log.w(TAG, "Cinemeta omitido: '$searchTitle' sigue en japonés y no hubo traducción ni TMDb key")
        }

        return null
    }

    private fun stripSeasonSuffix(raw: String): String {
        return raw
            .replace(Regex("""[\s　]+(第\s*\d+\s*期|シーズン\s*\d+|Season\s*\d+|Temporada\s*\d+|Part\s*\d+|パート\s*\d+).*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[\s　]+(完結編|最終章|新章)$"""), "")
            .trim()
    }

    private fun containsJapanese(text: String): Boolean {
        return Regex("""[\u3040-\u309F\u30A0-\u30FF\u4E00-\u9FAF]""").containsMatchIn(text)
    }

    private suspend fun resolveJapaneseViaJikan(jpTitle: String, hintType: String?): String? {
        return try {
            val builder = HttpUrl.Builder()
                .scheme("https")
                .host("api.jikan.moe")
                .addPathSegments("v4/anime")
                .addQueryParameter("q", jpTitle)
                .addQueryParameter("limit", "5")

            if (hintType.equals("movie", ignoreCase = true)) {
                builder.addQueryParameter("type", "movie")
            } else if (hintType.equals("series", ignoreCase = true) || hintType.equals("tv", ignoreCase = true)) {
                builder.addQueryParameter("type", "tv")
            }

            val body = FlavorWebNetwork.fetchCatalogJson(builder.build().toString()) ?: return null
            val data = JSONObject(body).optJSONArray("data") ?: return null
            if (data.length() == 0) return null

            // Buscar el anime base que coincida mejor con el título japonés original
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val titleJp = item.optString("title_japanese", "").trim()
                val titleEn = item.optString("title_english", "").takeIf { it.isNotBlank() && it != "null" }
                val titleDefault = item.optString("title", "").takeIf { it.isNotBlank() && it != "null" }

                if (titleJp.equals(jpTitle, ignoreCase = true) || titleJp.startsWith(jpTitle)) {
                    return titleEn ?: titleDefault
                }
            }

            // Fallback al primer resultado de Jikan
            val first = data.getJSONObject(0)
            first.optString("title_english").takeIf { it.isNotBlank() && it != "null" }
                ?: first.optString("title").takeIf { it.isNotBlank() && it != "null" }
        } catch (e: Exception) {
            Log.w(TAG, "Error Jikan: ${e.message}")
            null
        }
    }

    private suspend fun resolveViaTmdb(
        apiKey: String,
        cleanTitle: String,
        hintType: String?,
        yearHint: String?,
        language: String = "en-US"
    ): CatalogMatch? {
        return try {
            val searchUrl = HttpUrl.Builder()
                .scheme("https")
                .host("api.themoviedb.org")
                .addPathSegments("3/search/multi")
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("query", cleanTitle)
                .addQueryParameter("language", language)
                .addQueryParameter("include_adult", "false")
                .build()
                .toString()

            val body = FlavorWebNetwork.fetchCatalogJson(searchUrl) ?: return null
            val results = JSONObject(body).optJSONArray("results") ?: return null
            if (results.length() == 0) return null

            var bestObj: JSONObject? = null
            var bestScore = Int.MIN_VALUE
            // Preserva letras Unicode (\p{L}) y números (\p{N}) para no borrar kanji/kana
            val normQuery = cleanTitle.lowercase(Locale.US).replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val mediaType = item.optString("media_type", "")
                if (mediaType != "movie" && mediaType != "tv") continue

                val candidateTitle = if (mediaType == "movie") {
                    item.optString("title", "")
                } else {
                    item.optString("name", "")
                }.trim()
                val originalTitle = if (mediaType == "movie") {
                    item.optString("original_title", "")
                } else {
                    item.optString("original_name", "")
                }.trim()

                val id = item.optLong("id", -1L)
                if (candidateTitle.isBlank() || id <= 0L) continue

                val dateStr = if (mediaType == "movie") {
                    item.optString("release_date", "")
                } else {
                    item.optString("first_air_date", "")
                }
                val year = if (dateStr.length >= 4) dateStr.substring(0, 4) else ""

                val normCand = candidateTitle.lowercase(Locale.US).replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
                val normOrig = originalTitle.lowercase(Locale.US).replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

                var score = when {
                    normQuery.isNotEmpty() && (normCand == normQuery || normOrig == normQuery) -> 1000
                    normQuery.isNotEmpty() && (normCand.contains(normQuery) || normQuery.contains(normCand) || normOrig.contains(normQuery)) -> 600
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
                chosen.optString("original_title", "").ifBlank { chosen.optString("title", cleanTitle) }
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
