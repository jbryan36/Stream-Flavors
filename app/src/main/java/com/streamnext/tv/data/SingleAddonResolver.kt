package com.streamnext.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class SingleAddonResolver(
    private val addonBaseUrl: String,
    private val imdbKey: String = ""
) {

    fun extractImdbId(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        // Soporta formatos como tt15239678 o tt15239678:1:2 dentro de una URL o texto
        val episodeMatch = Regex("""(tt\d{6,9}:\d+:\d+)""").find(trimmed)
        if (episodeMatch != null) {
            return episodeMatch.groupValues[1]
        }

        val movieMatch = Regex("""(tt\d{6,9})""").find(trimmed)
        return movieMatch?.groupValues?.get(1)
    }

    suspend fun fetchStreams(imdbId: String, mediaType: String): Result<List<AddonStream>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanBase = addonBaseUrl.trimEnd('/')
                val endpoint = "$cleanBase/stream/$mediaType/$imdbId.json"
                val url = URL(endpoint)

                val connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Accept", "application/json")
                    if (imdbKey.isNotBlank()) {
                        setRequestProperty("X-Imdb-Key", imdbKey)
                    }
                }

                try {
                    val code = connection.responseCode
                    if (code !in 200..299) {
                        error("HTTP $code al consultar el addon")
                    }

                    val body = connection.inputStream.bufferedReader().use { it.readText() }
                    parseStreamsJson(body)
                } finally {
                    connection.disconnect()
                }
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
