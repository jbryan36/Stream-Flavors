package com.streamnext.tv.ui

import androidx.annotation.WorkerThread
import androidx.media3.common.C
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

object SkipSegments {

    enum class Kind(val label: String) {
        INTRO("Saltar Intro"),
        RECAP("Saltar Resumen"),
        CREDITS("Saltar Créditos")
    }

    data class Segment(
        val kind: Kind,
        val startMs: Long,
        val endMs: Long
    ) {
        fun contains(positionMs: Long, durationMs: Long): Boolean {
            val end = if (endMs == C.TIME_END_OF_SOURCE) durationMs else endMs
            return positionMs >= startMs && (end <= 0L || positionMs < end)
        }
    }

    private const val API_HOST = "api.theintrodb.org"
    private const val API_PATH = "/v4/media"
    private const val TIMEOUT_MS = 8000

    @WorkerThread
    fun fromTheIntroDb(identity: MediaIdentity, durationMs: Long): List<Segment> {
        val imdb = identity.imdbId ?: return emptyList()
        val query = StringBuilder("imdb_id=").append(imdb)
        if (identity.isEpisode()) {
            query.append("&season=").append(identity.season).append("&episode=").append(identity.episode)
        }
        if (durationMs > 0L) {
            query.append("&duration_ms=").append(durationMs)
        }

        val url = URL("https", API_HOST, "$API_PATH?$query")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("User-Agent", "StreamNextTV")
        }

        val segments = mutableListOf<Segment>()
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return segments
            val jsonStr = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8 * 1024)
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    out.write(buf, 0, read)
                }
                String(out.toByteArray(), StandardCharsets.UTF_8)
            }
            val json = JSONObject(jsonStr)
            addSegments(json.optJSONArray("intro"), Kind.INTRO, segments)
            addSegments(json.optJSONArray("recap"), Kind.RECAP, segments)
            addSegments(json.optJSONArray("credits"), Kind.CREDITS, segments)
        } finally {
            connection.disconnect()
        }
        return segments
    }

    private fun addSegments(array: JSONArray?, kind: Kind, out: MutableList<Segment>) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val seg = array.optJSONObject(i) ?: continue
            val start = if (seg.isNull("start_ms")) 0L else seg.optLong("start_ms", 0L)
            val end = if (seg.isNull("end_ms")) C.TIME_END_OF_SOURCE else seg.optLong("end_ms", C.TIME_END_OF_SOURCE)
            if (end == C.TIME_END_OF_SOURCE || end > start) {
                out.add(Segment(kind, start, end))
            }
        }
    }
}
