package com.streamnext.tv.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class SingleAddonResolver(
    private val addonBaseUrl: String,
    private val tmdbKey: String = ""
) {
    companion object {
        private const val TAG = "StreamNextAddon"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 15_000
    }

    suspend fun fetchStreams(
        tmdbId: String,
        mediaType: String,
        imdbId: String? = null,
        season: Int = 1,
        episode: Int = 1
    ): Result<List<AddonStream>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = normalizeBaseUrl(addonBaseUrl)
            require(cleanBase.isNotBlank()) { "La URL del addon está vacía." }

            val stremioType = if (mediaType.equals("series", ignoreCase = true) ||
                mediaType.equals("tv", ignoreCase = true)
            ) {
                "series"
            } else {
                "movie"
            }

            val streamId = buildStremioId(
                type = stremioType,
                imdbId = imdbId,
                tmdbId = tmdbId,
                season = season,
                episode = episode
            )

            val endpoint = "$cleanBase/stream/$stremioType/$streamId.json"
            val maskedEndpoint = maskToken(endpoint)
            Log.d(TAG, "GET $maskedEndpoint (type=$stremioType, id=$streamId)")

            val rawJson = httpGet(endpoint)
            parseStremioStreams(rawJson)
        }
    }

    private fun normalizeBaseUrl(rawUrl: String): String {
        return rawUrl
            .trim()
            .removeSuffix("/manifest.json")
            .trimEnd('/')
    }

    private fun buildStremioId(
        type: String,
        imdbId: String?,
        tmdbId: String,
        season: Int,
        episode: Int
    ): String {
        val cleanImdb = imdbId?.trim().orEmpty()
        val cleanTmdb = tmdbId.trim()

        val baseId = when {
            cleanImdb.startsWith("tt", ignoreCase = true) -> cleanImdb
            cleanTmdb.startsWith("tmdb:", ignoreCase = true) -> cleanTmdb
            cleanTmdb.isNotBlank() -> "tmdb:$cleanTmdb"
            else -> throw IllegalArgumentException("Sin imdbId ni tmdbId válido para consultar el addon.")
        }

        // Si ya incluye temporada:episodio (ej. tt0409591:1:1), se respeta tal cual
        if (type == "series" && baseId.count { it == ':' } < (if (baseId.startsWith("tmdb:")) 3 else 2)) {
            return "$baseId:$season:$episode"
        }
        return baseId
    }

    private fun httpGet(urlString: String): String {
        val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12; Chromecast) AppleWebKit/537.36")
            setRequestProperty("Accept", "application/json")
        }

        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                Log.e(TAG, "HTTP $code desde addon -> body=${body.take(200)}")
                throw IllegalStateException("El addon respondió HTTP $code")
            }
            body
        } finally {
            connection.disconnect()
        }
    }

    private fun parseStremioStreams(rawJson: String): List<AddonStream> {
        val root = JSONObject(rawJson)
        val streamsArray = root.optJSONArray("streams") ?: return emptyList()
        val results = mutableListOf<AddonStream>()

        val name = obj.optString("name").trim()
        val description = obj.optString("description").trim()
        val rawTitle = obj.optString("title").trim()
        val hints = obj.optJSONObject("behaviorHints")
        val filename = hints?.optString("filename")?.trim().orEmpty()
        val fileIdx = if (obj.has("fileIdx") && !obj.isNull("fileIdx")) obj.optInt("fileIdx", -1).takeIf { it >= 0 } else null

        val title = rawTitle
            .ifBlank { description }
            .ifBlank { name.ifBlank { "Fuente ${i + 1}" } }

        val combinedForQuality = "$name $title $filename"
        val quality = extractQualityLabel(combinedForQuality)

        for (i in 0 until streamsArray.length()) {
            val obj = streamsArray.optJSONObject(i) ?: continue
            val directUrl = obj.optString("url").trim()
            if (directUrl.isBlank()) continue

            val name = obj.optString("name").trim()
            val title = obj.optString("title")
                .ifBlank { obj.optString("description") }
                .trim()
                .ifBlank { name.ifBlank { "Fuente ${i + 1}" } }

            val quality = extractQualityLabel("$name $title")

            results.add(
                AddonStream(
                    id = "stremio-$i-${directUrl.hashCode()}",
                    title = title.replace("\n", " · "),
                    quality = quality,
                    url = directUrl
                )
            )
        }

        Log.d(TAG, "Streams parseados con URL directa: ${results.size}")
        return results
    }

    private fun extractQualityLabel(text: String): String {
        return when {
            text.contains("2160p", true) || text.contains("4K", true) -> "4K"
            text.contains("1080p", true) -> "1080p"
            text.contains("720p", true) -> "720p"
            text.contains("480p", true) -> "480p"
            else -> "HD"
        }
    }

    private fun maskToken(url: String): String {
        val idx = url.indexOf("/addon/")
        if (idx == -1) return url
        val streamIdx = url.indexOf("/stream/", idx)
        return if (streamIdx != -1) {
            url.substring(0, idx + 7) + "***" + url.substring(streamIdx)
        } else {
            url.substring(0, idx + 7) + "***"
        }
    }
}
