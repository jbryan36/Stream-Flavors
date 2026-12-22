package com.streamnext.tv.ui

import android.net.Uri

data class MediaIdentity(
    val imdbId: String?,
    val type: String?,
    val name: String?,
    val season: Int,
    val episode: Int
) {
    fun isEpisode(): Boolean = type == "series" && season >= 0 && episode >= 0

    companion object {
        fun fromUri(uri: Uri?): MediaIdentity? {
            if (uri == null || uri.isOpaque) return null

            var imdbId = uri.getQueryParameter("media_id")
            if (imdbId != null && !imdbId.matches(Regex("tt\\d{5,10}"))) {
                imdbId = null
            }

            var type = uri.getQueryParameter("media_type")
            if (type != "movie" && type != "series") {
                type = null
            }

            val name = uri.getQueryParameter("name")

            var season = -1
            var episode = -1
            val segments = uri.pathSegments
            val playback = segments.indexOf("playback")
            if (playback >= 0 && segments.size > playback + 5) {
                season = parseNumber(segments[playback + 4])
                episode = parseNumber(segments[playback + 5])
            }

            if (imdbId == null && name.isNullOrBlank()) return null
            return MediaIdentity(imdbId, type, name, season, episode)
        }

        private fun parseNumber(value: String?): Int {
            return if (value != null && value.matches(Regex("\\d{1,4}"))) value.toInt() else -1
        }
    }
}
