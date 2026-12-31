package com.streamnext.tv.data

import android.content.Context
import android.net.Uri
import android.text.Html
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

class AppleDlResolver(context: Context) : FlavorDlResolver {

    private val appContext = context.applicationContext
    private val cache = appContext.getSharedPreferences("apple_dl_cache", Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "AppleDlTrace"
    }

    override fun canHandle(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        return scheme in listOf("com.apple.tv", "videos") || host.contains("tv.apple.com")
    }

    override suspend fun resolve(rawUri: Uri): DlResolvedMedia? = withContext(Dispatchers.IO) {
        Log.i(TAG, "1. RAW_URI recibido: $rawUri")

        val parsed = normalizeAppleUri(rawUri)
        if (parsed == null) {
            Log.e(TAG, "2. ERROR: normalizeAppleUri devolvió null para $rawUri")
            return@withContext null
        }
        Log.i(TAG, "2. EXTRAÍDO -> umcId=${parsed.umcId} | slugTitle=${parsed.slugTitle} | webUrl=${parsed.webUrl}")

        // 1. Consulta en índice local (0 ms)
        cache.getString(parsed.cacheKey, null)?.let { saved ->
            Log.i(TAG, "3. CACHE HIT (0 ms) -> $saved")
            return@withContext deserialize(saved)
        }

        // 2. Vía A: HTML directo de tv.apple.com (ficha pública con JSON-LD y og:title)
        val html = FlavorWebNetwork.fetchHtml(parsed.webUrl)
        Log.d(TAG, "3A. Apple TV HTML length=${html?.length ?: 0}")
        val directMeta = html?.let { extractAppleMetadata(it) }
        Log.d(TAG, "3A. DirectMeta=$directMeta")

        // 3. Vía B (else): Slug de la URL o búsqueda en DuckDuckGo con "apple tv <umcId>"
        val finalMeta = when {
            directMeta != null -> directMeta
            !parsed.slugTitle.isNullOrBlank() -> AppleHtmlMeta(
                title = parsed.slugTitle,
                year = null,
                isSeries = parsed.isSeriesHint
            )
            else -> {
                val searchMeta = resolveViaAppleSearch(parsed.umcId)
                Log.d(TAG, "3B. SearchMeta (DuckDuckGo)=$searchMeta")
                searchMeta
            }
        }

        if (finalMeta == null) {
            Log.e(TAG, "4. FALLO: No se pudo sacar título para umcId=${parsed.umcId}")
            return@withContext null
        }

        Log.i(TAG, "4. TÍTULO LIMPIO -> title='${finalMeta.title}' year=${finalMeta.year} isSeries=${finalMeta.isSeries}")

        // 4. Resuelve el ttXXXXXXX en TMDb
        val config = WatchNextConfigReader.readConfig(
            context = appContext,
            fallbackTmdbKey = "",
            fallbackAddonUrl = ""
        )

        val hintType = if (finalMeta.isSeries) "series" else "movie"
        val match = CatalogMatchResolver.resolveToImdb(
            apiKey = config.tmdbKey,
            rawTitle = finalMeta.title,
            hintType = hintType,
            yearHint = finalMeta.year
        )

        if (match == null) {
            Log.e(TAG, "5. FALLO: No se encontró ttXXXXXXX para '${finalMeta.title}'")
            return@withContext null
        }

        val result = DlResolvedMedia(
            imdbId = match.imdbId,
            type = match.mediaType,
            title = match.title
        )

        cache.edit().putString(parsed.cacheKey, serialize(result)).apply()
        Log.i(TAG, "5. ÉXITO -> Guardado en caché: ${parsed.cacheKey} -> $result")
        result
    }

    private data class ParsedAppleLink(
        val webUrl: String,
        val cacheKey: String,
        val umcId: String,
        val slugTitle: String?,
        val isSeriesHint: Boolean
    )

    private data class AppleHtmlMeta(
        val title: String,
        val year: String?,
        val isSeries: Boolean
    )

    private fun normalizeAppleUri(uri: Uri): ParsedAppleLink? {
        val full = uri.toString()
        val path = uri.path.orEmpty()

        // ID típico de Apple TV: umc.cmc.3t6dvnnr87zwd4wmvtxx5daa2
        val umcId = Regex("""(umc\.cmc\.[a-zA-Z0-9]+)""").find(full)?.groupValues?.getOrNull(1)
            ?: path.trimEnd('/').substringAfterLast('/').takeIf { it.isNotBlank() }
            ?: return null

        val isSeriesHint = path.contains("/show/", ignoreCase = true) || path.contains("/season/", ignoreCase = true)

        // Si la URL es /jp/movie/nombre-pelicula/umc.cmc.xxx, extraemos "nombre pelicula" como respaldo
        val slugRaw = Regex("""/(?:movie|show)/([^/]+)/umc\.cmc\.""").find(path)?.groupValues?.getOrNull(1)
        val slugTitle = slugRaw
            ?.replace('-', ' ')
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        val webUrl = if (uri.scheme?.startsWith("http", ignoreCase = true) == true && path.isNotBlank()) {
            Uri.Builder()
                .scheme("https")
                .authority("tv.apple.com")
                .appendEncodedPath(path.trimStart('/'))
                .build()
                .toString()
        } else {
            "https://apple.com"
        }

        return ParsedAppleLink(
            webUrl = webUrl,
            cacheKey = "apple:$umcId",
            umcId = umcId,
            slugTitle = slugTitle,
            isSeriesHint = isSeriesHint
        )
    }

    private fun resolveViaAppleSearch(umcId: String): AppleHtmlMeta? {
        return try {
            val ddgUrl = Uri.Builder()
                .scheme("https")
                .authority("https://duckduckgo.com")
                .appendPath("html")
                .appendPath("")
                .appendQueryParameter("q", "apple tv $umcId")
                .build()

            val request = Request.Builder()
                .url(ddgUrl.toString())
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9,ja;q=0.8")
                .build()

            val searchHtml = FlavorWebNetwork.webClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            } ?: return null

            val matches = Regex(
                """<a[^>]+class=["']result__a["'][^>]*>(.*?)</a>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            ).findAll(searchHtml)

            for (match in matches) {
                val rawSnippet = match.groupValues.getOrNull(1) ?: continue
                val decoded = Html.fromHtml(rawSnippet, Html.FROM_HTML_MODE_LEGACY).toString()

                if (isGenericAppleTitle(decoded)) continue

                val clean = cleanAppleTitle(decoded)
                if (clean.isNotBlank()) {
                    val isSeries = searchHtml.contains("/show/", ignoreCase = true) ||
                        decoded.contains("Season", ignoreCase = true) ||
                        decoded.contains("シーズン")
                    return AppleHtmlMeta(title = clean, year = null, isSeries = isSeries)
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun extractAppleMetadata(html: String): AppleHtmlMeta? {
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
                if (ldName.isNotBlank() && !isGenericAppleTitle(ldName)) {
                    val isSeries = ldType.equals("TVSeries", ignoreCase = true)
                    return AppleHtmlMeta(title = cleanAppleTitle(ldName), year = ldYear, isSeries = isSeries)
                }
            } catch (_: Exception) { }
        }

        val rawTitle = Regex(
            """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.getOrNull(1)
            ?: Regex("""<title>(.*?)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
            ?: return null

        val decoded = Html.fromHtml(rawTitle, Html.FROM_HTML_MODE_LEGACY).toString()
        if (isGenericAppleTitle(decoded)) return null

        val cleanTitle = cleanAppleTitle(decoded)
        if (cleanTitle.isBlank()) return null

        val isSeries = html.contains("\"@type\":\"TVSeries\"", ignoreCase = true) ||
            html.contains("/show/", ignoreCase = true) ||
            html.contains("Season 1", ignoreCase = true) ||
            html.contains("シーズン1")

        return AppleHtmlMeta(title = cleanTitle, year = null, isSeries = isSeries)
    }

    private fun isGenericAppleTitle(raw: String): Boolean {
        val t = raw.trim()
        return t.equals("Apple TV", ignoreCase = true) ||
            t.equals("Apple TV+", ignoreCase = true) ||
            t.contains("Browse Apple TV", ignoreCase = true) ||
            t.contains("Apple TV App", ignoreCase = true)
    }

    private fun cleanAppleTitle(raw: String): String {
        return raw
            .replace(Regex("""^(Watch|Ver)\s+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""を観る\s*[-|•].$"""), "")
            .replace(Regex("""\s[-|•]\sApple\sTV+?\s*(\(JP\)|\(US\))?.*$""", RegexOption.IGNORE_CASE), "")
       .trim()
    }
    private fun serialize(item: DlResolvedMedia): String =
        JSONObject().apply {
            put("imdbId", item.imdbId)
            put("type", item.type)
            put("title", item.title)
    }.toString()
    private fun deserialize(raw: String): DlResolvedMedia? = try {
        val o = JSONObject(raw)
            DlResolvedMedia(o.getString("imdbId"), o.getString("type"), o.getString("title"))
        } catch (_: Exception) {
        null
        }
    }
