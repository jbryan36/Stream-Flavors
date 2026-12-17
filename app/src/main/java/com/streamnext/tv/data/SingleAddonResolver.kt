package com.streamnext.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class SingleAddonResolver(
    private val addonBaseUrl: String,
    private val tmdbKey: String = ""
) {

    fun extractTmdbId(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val episodeColonMatch = Regex("""(?:tmdb:)?(\d+:\d+:\d+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (episodeColonMatch != null) return episodeColonMatch.groupValues[1]

        val tvEpisodePathMatch = Regex("""/(?:tv|series)/(\d+)/season/(\d+)/episode/(\d+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (tvEpisodePathMatch != null) {
            val (showId, season, ep) = tvEpisodePathMatch.destructured
            return "$showId:$season:$ep"
        }

        val paramMatch = Regex("""(?:tmdb_?id|id)[=:](\d+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (paramMatch != null) return paramMatch.groupValues[1]

        val tmdbPrefixMatch = Regex("""tmdb[:/](\d+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (tmdbPrefixMatch != null) return tmdbPrefixMatch.groupValues[1]

        val pathMatch = Regex("""/(?:movie|tv|series)/(\d+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (pathMatch != null) return pathMatch.groupValues[1]

        val numericMatch = Regex("""\b(\d{1,9})\b""").find(trimmed)
        return numericMatch?.groupValues?.get(1)
    }

    suspend fun fetchStreams(tmdbId: String, mediaType: String): Result<List<AddonStream>> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (addonBaseUrl.isBlank() || addonBaseUrl.contains("ejemplo.local")) {
                    error("Configura primero la URL del addon en YT-WatchNext")
                }

                val cleanBase = addonBaseUrl
                    .trimEnd('/')
                    .removeSuffix("/manifest.json")

                val normalizedId = tmdbId.trim()
                val candidates = buildList {
                    if (!normalizedId.startsWith("tmdb:", ignoreCase = true) &&
                        !normalizedId.startsWith("tt", ignoreCase = true)
                    ) {
                        add("tmdb:$normalizedId")
                    }
                    add(normalizedId)
                }

                var lastError = ""
                for (candidateId in candidates) {
                    val endpoint = "$cleanBase/stream/$mediaType/$candidateId.json"
                    val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 8000
                        readTimeout = 8000
                        setRequestProperty("Accept", "application/json")
                    }

                    try {
                        val code = connection.responseCode
                        if (code in 200..299) {
                            val body = connection.inputStream.bufferedReader().use { it.readText() }
                            return@runCatching parseStreamsJson(body)
                        }
                        lastError = "HTTP $code en /stream/$mediaType/$candidateId.json"
                    } finally {
                        connection.disconnect()
                    }
                }

                error(lastError.ifBlank { "No se encontraron streams en el addon" })
            }
        }

    private fun parseStreamsJson(rawJson: String): List<AddonStream> {
        val root = JSONObject(rawJson)
        val streamsArray: JSONArray = root.optJSONArray("streams") ?: return emptyList()
        val result = mutableListOf<AddonStream>()

        for (i in 0 until streamsArray.length()) {
            val obj = streamsArray.optJSONObject(i) ?: continue
            val streamUrl = obj.optString("url").trim()
            if (streamUrl.isEmpty()) continue

            val name = obj.optString("name").trim()
            val title = obj.optString("title").trim()
            val displayTitle = when {
                title.isNotEmpty() && name.isNotEmpty() -> "$name · $title"
                title.isNotEmpty() -> title
                name.isNotEmpty() -> name
                else -> "Stream ${i + 1}"
            }

            val quality = when {
                displayTitle.contains("2160p", true) || displayTitle.contains("4k", true) -> "4K"
                displayTitle.contains("1080p", true) -> "1080p"
                displayTitle.contains("720p", true) -> "720p"
                else -> "HD"
            }

            result.add(
                AddonStream(
                    id = obj.optString("infoHash").ifBlank { "stream-$i" },
                    title = displayTitle,
                    quality = quality,
                    url = streamUrl
                )
            )
        }
        return result
    }
}
