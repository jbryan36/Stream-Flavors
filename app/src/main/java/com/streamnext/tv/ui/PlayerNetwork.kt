package com.streamnext.tv.ui

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
object PlayerNetwork {
    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val sharedPool = ConnectionPool(5, 5, TimeUnit.MINUTES)

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(sharedPool)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    fun createDataSourceFactory(
        context: Context,
        proxyHeaders: Map<String, String> = emptyMap()
    ): DataSource.Factory {
        val entries = proxyHeaders.entries.toList()
        val userAgent = entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value ?: DEFAULT_USER_AGENT

        val cleanHeaders = entries
            .filterNot { it.key.equals("User-Agent", ignoreCase = true) }
            .associate { it.key to it.value }

        val okHttpFactory = OkHttpDataSource.Factory(client)
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(cleanHeaders)

        return DefaultDataSource.Factory(context, okHttpFactory)
    }
}
