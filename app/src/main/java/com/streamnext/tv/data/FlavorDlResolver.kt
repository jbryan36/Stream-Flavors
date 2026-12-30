package com.streamnext.tv.data

import android.net.Uri

data class DlResolvedMedia(
    val imdbId: String,
    val type: String, // "movie" o "series"
    val title: String
)

interface FlavorDlResolver {
    fun canHandle(uri: Uri): Boolean
    suspend fun resolve(rawUri: Uri): DlResolvedMedia?
}
