package com.streamnext.tv.next

import android.content.Intent
import android.net.Uri

data class NextContext(
    val streamUrl: String = "",
    val stremioUri: String = "",
    val imdbId: String = "",
    val mediaType: String = "movie", // "movie" o "series"
    val title: String = "",
    val season: Int = 1,
    val episode: Int = 1
)

object NextSession {
    @Volatile
    var current: NextContext = NextContext()
        private set

    private val ttRegex = Regex("""(tt\d{6,10})""", RegexOption.IGNORE_CASE)
    private val seRegex = Regex("""(?:tt\d{6,10}:|[sS])(\d{1,2})(?::|[eE]|[xX])(\d{1,3})""")

    /**
     * Se llama una sola vez al iniciar la reproducción sin alterar PlaybackSession
     */
    fun captureFromIntent(
        intent: Intent?,
        streamUrl: String,
        rawTitle: String,
        explicitImdbId: String = "",
        explicitType: String = "",
        explicitSeason: Int = 0,
        explicitEpisode: Int = 0
    ): NextContext {
        val dataStr = intent?.dataString.orEmpty()
        val combinedText = "$dataStr $streamUrl $rawTitle $explicitImdbId"

        val detectedTt = explicitImdbId.substringBefore(":").takeIf { it.startsWith("tt") }
            ?: ttRegex.find(combinedText)?.groupValues?.getOrNull(1).orEmpty()

        val seMatch = seRegex.find(combinedText)
        val detectedSeason = if (explicitSeason > 0) explicitSeason
        else seMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1

        val detectedEpisode = if (explicitEpisode > 0) explicitEpisode
        else seMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 1

        val isSeries = explicitType.equals("series", ignoreCase = true) ||
            dataStr.contains("/series/", ignoreCase = true) ||
            seMatch != null

        val resolvedType = if (isSeries) "series" else "movie"

        current = NextContext(
            streamUrl = streamUrl,
            stremioUri = dataStr,
            imdbId = detectedTt,
            mediaType = resolvedType,
            title = rawTitle,
            season = detectedSeason,
            episode = detectedEpisode
        )
        return current
    }

    fun clear() {
        current = NextContext()
    }
}
