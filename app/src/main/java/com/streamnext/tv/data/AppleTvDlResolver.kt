package com.streamnext.tv.data

import android.content.Context
import android.net.Uri
import android.text.Html
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class AppleTvDlResolver(context: Context) {

    data class AppleTvResolved(
        val imdbId: String,
        val type: String, // "movie" o "series"
        val title: String
    )

    private val appContext = context.applicationContext
    private val cache = appContext.getSharedPreferences("appletv_dl_cache", Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "AppleTvDlTrace"
    }

    fun canHandle(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        return scheme in listOf("com.apple.tv", "videos") || host.contains("https://apple.com")
    }

    suspend fun resolve(rawUri: Uri): AppleTvResolved? = withContext(Dispatchers.IO) {
        Log.i(TAG, "1. RAW_URI recibido: $rawUri")

        val path = rawUri.path.orEmpty()
        // Si es un episodio con ?showId=umc.cmc..., priorizamos el showId de la serie
        val showId = rawUri.getQueryParameter("showId")?.takeIf { it.startsWith("umc.cmc.") }
        val pathId = Regex("""(umc\.cmc\.[a-zA-Z0-9]+)""").find(path)?.groupValues?.getOrNull(1)
            ?: path.trimEnd('/').substringAfterLast('/').takeIf { it.isNotBlank() }

        val targetId = showId ?: pathId
        if (targetId.isNullOrBlank()) {
            Log.e(TAG, "2. ERROR: No se pudo extraer umc.cmc ID de $rawUri")
            return@withContext null
        }

        val cacheKey = "appletv:$targetId"
        Log.i(TAG, "2. EXTRAÍDO -> targetId=$targetId | cacheKey=$cacheKey")

        // 1. Consulta en caché local (0 ms)
        cache.getString(cacheKey, null)?.let { saved ->
            Log.i(TAG, "3. CACHE HIT (0 ms) -> $saved")
            return@withContext deserialize(saved)
        }

        // Si había showId en query, consultamos la ficha de la serie (/show/<showId>); si no, la URL limpia sin params de tracking
        val targetUrl = if (showId != null) {
            "https://apple.com"
        } else {
            rawUri.buildUpon().clearQuery().build().toString()
        }

        // 2. Vía A: HTML público de https://apple.com
        val html = FlavorWebNetwork.fetchHtml(targetUrl)
        Log.d(TAG, "3A. AppleTV HTML length=${html?.length ?: 0}")
        val directMeta = html?.let { extractAppleMetadata(it, path, showId != null) }
        Log.d(TAG, "3A. DirectMeta=$directMeta")

        // 3. Vía B: Fallback instantáneo usando el slug inglés de la URL (ej. "spider-man-far-from-home")
        val finalMeta = directMeta ?: extractFromSlug(path, showId != null).also {
            Log.d(TAG, "3B. SlugFallbackMeta=$it")
        }

        if (finalMeta == null) {
            Log.e(TAG, "4. FALLO: No se pudo obtener título para $rawUri")
            return@withContext null
        }

        Log.i(TAG, "4. TÍTULO LIMPIO -> title='${finalMeta.title}' year=${finalMeta.year} isSeries=${finalMeta.isSeries}")

        val config = WatchNextConfigReader.readConfig(
            context = appContext,
            fallbackTmdbKey = "",
            fallbackAddonUrl = ""
        )

        val match = CatalogMatchResolver.resolveToImdb(
            apiKey = config.tmdbKey,
            rawTitle = finalMeta.title,
            hintType = if (finalMeta.isSeries) "series" else "movie",
            yearHint = finalMeta.year
        )

        if (match == null) {
            Log.e(TAG, "5. FALLO: No se encontró ttXXXXXXX para '${finalMeta.title}'")
            return@withContext null
        }

        val result = AppleTvResolved(
            imdbId = match.imdbId,
            type = match.mediaType,
            title = match.title
        )

        cache.edit().putString(cacheKey, serialize(result)).apply()
        Log.i(TAG, "5. ÉXITO -> Guardado en caché: $cacheKey -> $result")
        result
    }

    private data class AppleHtmlMeta(
        val title: String,
        val year: String?,
        val isSeries: Boolean
    )

    private fun extractAppleMetadata(html: String, path: String, hasShowId: Boolean): AppleHtmlMeta? {
        // 1. JSON-LD (https://apple.com siempre incluye Movie o TVSeries con título y fecha)
        val ldJsonMatch = Regex(
            """<script[^>]+type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        ).find(html)?.groupValues?.getOrNull(1)

        if (!ldJsonMatch.isNullOrBlank()) {
            try {
                val json = JSONObject(ldJsonMatch.trim())
                val ldName = json.optString("name").trim()
                val ldType = json.optString("@type")
                val datePublished = json.optString("datePublished").ifBlank { json.optString("dateCreated") }
                val ldYear = Regex("""(\d{4})""").find(datePublished)?.groupValues?.getOrNull(1)
                if (ldName.isNotBlank() && !ldName.equals("Apple TV", ignoreCase = true)) {
                    val isSeries = hasShowId || ldType.equals("TVSeries", ignoreCase = true) || path.contains("/show/", ignoreCase = true)
                    return AppleHtmlMeta(title = cleanAppleTitle(ldName), year = ldYear, isSeries = isSeries)
                }
            } catch (_: Exception) { }
        }

        // 2. Fallback: og:title o <title>
        val rawTitle = Regex(
            """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.getOrNull(1)
            ?: Regex("""<title>(.*?)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
            ?: return null

        val cleanTitle = cleanAppleTitle(Html.fromHtml(rawTitle, Html.FROM_HTML_MODE_LEGACY).toString())
        if (cleanTitle.isBlank() || cleanTitle.equals("Apple TV", ignoreCase = true)) return null

        val isSeries = hasShowId ||
            html.contains("\"@type\":\"TVSeries\"", ignoreCase = true) ||
            path.contains("/show/", ignoreCase = true)

        return AppleHtmlMeta(title = cleanTitle, year = null, isSeries = isSeries)
    }

    private fun extractFromSlug(path: String, hasShowId: Boolean): AppleHtmlMeta? {
        // Ej: /jp/movie/spider-man-far-from-home/umc.cmc.1xnsjqmhn8a93iy2vgj36w3d1
        val segments = path.trim('/').split('/')
        val umcIndex = segments.indexOfFirst { it.startsWith("umc.cmc.") }
        if (umcIndex <= 0) return null

        val slug = segments[umcIndex - 1]
        if (slug in listOf("movie", "show", "episode", "season")) return null

        val titleFromSlug = slug.replace('-', ' ').trim()
        if (titleFromSlug.isBlank()) return null

        val isSeries = hasShowId || path.contains("/show/", ignoreCase = true) || path.contains("/episode/", ignoreCase = true)
        return AppleHtmlMeta(title = titleFromSlug, year = null, isSeries = isSeries)
    }

    private fun cleanAppleTitle(raw: String): String {
        return raw
            .replace(Regex("""^(Watch|Ver|Stream)\s+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""を観る\s*[-|•].*$"""), "")
            .replace(Regex("""\s*[-|•]\s*Apple\s*TV\+?.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private fun serialize(item: AppleTvResolved): String =
        JSONObject().apply {
            put("imdbId", item.imdbId)
            put("type", item.type)
            put("title", item.title)
        }.toString()

    private fun deserialize(raw: String): AppleTvResolved? = try {
        val o = JSONObject(raw)
        AppleTvResolved(o.getString("imdbId"), o.getString("type"), o.getString("title"))
    } catch (_: Exception) {
        null
    }
}
