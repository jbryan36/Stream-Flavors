package com.streamnext.tv.next

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.json.JSONObject

data class NextAddonConfig(
    val addonBaseUrl: String,
    val connectTimeoutMs: Int = 5000,
    val readTimeoutMs: Int = 8000
)

data class ResolvedStreamCandidate(
    val title: String,
    val url: String?,
    val infoHash: String? = null,
    val quality: String? = null
)

class NextNetwork(
    private val configProvider: () -> NextAddonConfig?,
    private val ioExecutor: ExecutorService = Executors.newFixedThreadPool(2)
) {
    private var activeTask: Future<*>? = null

    fun resolveStreams(
        mediaType: String,
        imdbId: String,
        season: Int? = null,
        episode: Int? = null,
        callback: (Result<List<ResolvedStreamCandidate>>) -> Unit
    ) {
        activeTask?.cancel(true)

        val config = configProvider()
        if (config == null || config.addonBaseUrl.isBlank()) {
            callback(Result.failure(IllegalStateException("NextNetwork sin configuración de addon")))
            return
        }

        val normalizedBase = config.addonBaseUrl.removeSuffix("/manifest.json").trimEnd('/')
        val cleanId = imdbId.trim().substringBefore(":")
        val streamId = if (mediaType == "series" && season != null && episode != null) {
            "$cleanId:$season:$episode"
        } else {
            cleanId
        }
        val endpoint = "$normalizedBase/stream/$mediaType/$streamId.json"

        activeTask = ioExecutor.submit {
            val result = runCatching {
                val rawJson = fetchJson(endpoint, config.connectTimeoutMs, config.readTimeoutMs)
                parseStreams(rawJson)
            }
            callback(result)
        }
    }

    fun cancelPending() {
        activeTask?.cancel(true)
        activeTask = null
    }

    fun shutdown() {
        cancelPending()
        ioExecutor.shutdownNow()
    }

    private fun fetchJson(endpoint: String, connectMs: Int, readMs: Int): String {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectMs
            readTimeout = readMs
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
        }
        return conn.inputStream.use { it.bufferedReader().readText() }
    }

    private fun parseStreams(rawJson: String): List<ResolvedStreamCandidate> {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("streams") ?: return emptyList()
        val out = mutableListOf<ResolvedStreamCandidate>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val url = obj.optString("url").trim().takeIf { it.isNotBlank() }
            val infoHash = obj.optString("infoHash").trim().takeIf { it.isNotBlank() }
            if (url == null && infoHash == null) continue

            val rawName = obj.optString("name").replace("\n", " • ").trim()
            val rawTitle = obj.optString("title").lineSequence().firstOrNull().orEmpty().trim()
            val displayTitle = listOf(rawName, rawTitle)
                .filter { it.isNotBlank() }
                .joinToString(" - ")
                .ifBlank { "Fuente ${i + 1}" }

            out += ResolvedStreamCandidate(
                title = displayTitle,
                url = url,
                infoHash = infoHash
            )
        }
        return out
    }
}
