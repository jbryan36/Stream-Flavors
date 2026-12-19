package com.streamnext.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object LaunchTest {

    data class TestResult(
        val title: String,
        val mediaType: String,
        val idUsed: String,
        val streams: List<AddonStream>
    )

    suspend fun runNarutoTest(
        addonBaseUrl: String,
        imdbId: String = "tt0409591",
        tmdbId: String = "46260:1:1",
        mediaType: String = "series"
    ): Result<TestResult> = withContext(Dispatchers.IO) {
        val resolver = SingleAddonResolver(
            addonBaseUrl = addonBaseUrl,
            tmdbKey = ""
        )

        val fetchResult = resolver.fetchStreams(
            tmdbId = tmdbId,
            mediaType = mediaType,
            imdbId = imdbId
        )

        fetchResult.map { streams ->
            TestResult(
                title = "Naruto",
                mediaType = mediaType,
                idUsed = imdbId.ifBlank { tmdbId },
                streams = streams
            )
        }
    }
}
