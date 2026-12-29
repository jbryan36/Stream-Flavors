package com.streamnext.tv.ui

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import kotlinx.coroutines.delay
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
object PlayerNetwork {
    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val sharedPool = ConnectionPool(5, 5, TimeUnit.MINUTES)

    // Cliente dedicado para consultar Addons / Scrapers (resuelve HTTP 504 por espera corta)
    val addonClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(sharedPool)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    // Cliente dedicado para reproducción de video en Media3
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(sharedPool)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

suspend fun getAddonJson(url: String, maxRetries: Int = 2): Pair<Int, String> {
    val request = Request.Builder()
        .url(url)
        .header("User-Agent", DEFAULT_USER_AGENT)
        .header("Accept", "application/json")
        .build()

    var attempt = 0
    while (true) {
        val outcome: Result<Pair<Int, String>> = try {
            addonClient.newCall(request).execute().use { response ->
                Result.success(response.code to response.body?.string().orEmpty())
            }
        } catch (e: SocketTimeoutException) {
            Result.failure(e)
        } catch (e: IOException) {
            Result.failure(e)
        }

        val exception = outcome.exceptionOrNull()
        if (exception != null) {
            if (exception is SocketTimeoutException && attempt < maxRetries) {
                attempt++
                delay(1500L * attempt)
                continue
            }
            throw exception
        }

        val (code, body) = outcome.getOrThrow()
        if ((code == 502 || code == 503 || code == 504) && attempt < maxRetries) {
            attempt++
            delay(1500L * attempt)
            continue
        }
        return code to body
    }
}

    fun createDataSourceFactory(
        context: Context,
        proxyHeaders: Map<String, String> = emptyMap()
    ): DataSource.Factory {
        val entries = proxyHeaders.entries.toList()
        val userAgent = entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value?.takeIf { it.isNotBlank() } ?: DEFAULT_USER_AGENT

        val finalHeaders = mutableMapOf(
            "Accept" to "*/*",
            "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8"
        )

        entries
            .filterNot { it.key.equals("User-Agent", ignoreCase = true) }
            .forEach { (key, value) ->
                if (value.isNotBlank()) {
                    finalHeaders[key] = value
                }
            }

        val okHttpFactory = OkHttpDataSource.Factory(client)
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(finalHeaders)

        return DefaultDataSource.Factory(context, okHttpFactory)
    }
}
