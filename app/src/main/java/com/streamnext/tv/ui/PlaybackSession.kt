package com.streamnext.tv.ui

import android.content.Context

object PlaybackSession {
    private const val PREFS_NAME = "streamnext_session"
    private const val KEY_PREFERRED_ENGINE = "preferred_engine"

    var currentUrl: String = ""
    var streamTitle: String = ""
    var subtitleUrl: String = ""
    var sourceNames: List<String> = emptyList()
    var sourceUrls: List<String> = emptyList()
    var resumePositionMs: Long = 0L

    // Contexto persistente de Stremio para NextOverlay y cambios de motor
    var stremioLink: String = ""
    var imdbId: String = ""
    var mediaType: String = "movie" // "movie" o "series"
    var season: Int = 1
    var episode: Int = 1

    fun getPreferredEngine(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREFERRED_ENGINE, "AUTO") ?: "AUTO"
    }

    fun setPreferredEngine(context: Context, engine: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREFERRED_ENGINE, engine)
            .apply()
    }

    fun updateFrom(
        url: String,
        title: String,
        subUrl: String,
        names: List<String>,
        urls: List<String>,
        positionMs: Long = 0L,
        stremioUri: String = stremioLink,
        imdb: String = imdbId,
        type: String = mediaType,
        s: Int = season,
        ep: Int = episode
    ) {
        currentUrl = url
        streamTitle = title
        subtitleUrl = subUrl
        sourceNames = names
        sourceUrls = urls
        resumePositionMs = positionMs
        stremioLink = stremioUri
        imdbId = imdb
        mediaType = type
        season = s
        episode = ep
    }

    // Actualiza solo el enlace activo al cambiar de fuente en el Drawer
    fun switchSource(newUrl: String, newPositionMs: Long = 0L) {
        currentUrl = newUrl
        resumePositionMs = newPositionMs
    }
}
