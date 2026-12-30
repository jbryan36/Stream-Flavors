package com.streamnext.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object FlavorWebNetwork {

    private const val WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    // CookieJar ligero en memoria para soportar redirecciones de Amazon / Netflix
    private val memoryCookieJar = object : CookieJar {
        private val store = ConcurrentHashMap<String, List<Cookie>>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (cookies.isNotEmpty()) {
                store[url.host] = cookies
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            return store[url.host].orEmpty()
        }
    }

    val webClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(memoryCookieJar)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /**
     * Descarga el HTML de una ficha web (Amazon, Netflix, Disney+, etc.)
     * simulando una petición real de navegador.
     */
    suspend fun fetchHtml(url: String, acceptLanguage: String = "en-US,en;q=0.9"): String? =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", WEB_USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", acceptLanguage)
                    .header("Cache-Control", "no-cache")
                    .header("Upgrade-Insecure-Requests", "1")
                    .build()

                webClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful) response.body?.string() else null
                }
            } catch (_: Exception) {
                null
            }
        }

    /**
     * Consulta catálogos JSON ligeros (como Cinemeta) para mapear Título -> IMDb ID.
     */
    suspend fun fetchCatalogJson(url: String): String? =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", WEB_USER_AGENT)
                    .header("Accept", "application/json")
                    .build()

                webClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful) response.body?.string() else null
                }
            } catch (_: Exception) {
                null
            }
        }

    suspend fun searchFreeWeb(query: String): String? =
        withContext(Dispatchers.IO) {
            try {
                val encodedQuery = java.net.URLEncoder.encode(query, "UTF-8")
                val url = "https://duckduckgo.com"
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", WEB_USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9,ja;q=0.8")
                    .build()

                webClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful) response.body?.string() else null
                }
            } catch (_: Exception) {
                null
            }
        }
}
