package com.streamnext.tv.data

import android.content.Context
import android.net.Uri

data class ResolvedDlTarget(
    val imdbId: String,
    val type: String, // "movie" o "series"
    val title: String
)

class UniversalDlRouter(context: Context) {

    private val prime = PrimeDlResolver(context)
    private val netflix = NetflixDlResolver(context)
    private val disney = DisneyDlResolver(context)
    private val appleTv = AppleTvDlResolver(context)
    private val hulu = HuluDlResolver(context)

    fun canHandle(uri: Uri): Boolean {
        return prime.canHandle(uri) ||
            netflix.canHandle(uri) ||
            disney.canHandle(uri) ||
            appleTv.canHandle(uri) ||
            hulu.canHandle(uri)
    }

    suspend fun resolve(uri: Uri): ResolvedDlTarget? {
        return when {
            prime.canHandle(uri) -> prime.resolve(uri)?.let {
                ResolvedDlTarget(it.imdbId, it.type, it.title)
            }
            netflix.canHandle(uri) -> netflix.resolve(uri)?.let {
                ResolvedDlTarget(it.imdbId, it.type, it.title)
            }
            disney.canHandle(uri) -> disney.resolve(uri)?.let {
                ResolvedDlTarget(it.imdbId, it.type, it.title)
            }
            appleTv.canHandle(uri) -> appleTv.resolve(uri)?.let {
                ResolvedDlTarget(it.imdbId, it.type, it.title)
            }
            hulu.canHandle(uri) -> hulu.resolve(uri)?.let {
                ResolvedDlTarget(it.imdbId, it.type, it.title)
            }
            else -> null
        }
    }
}
