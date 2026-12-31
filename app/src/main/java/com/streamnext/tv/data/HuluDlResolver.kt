package com.streamnext.tv.data

import android.content.Context
import android.net.Uri
import android.text.Html
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class HuluDlResolver(context: Context) {

    data class HuluResolved(
        val imdbId: String,
        val type: String, // "movie" o "series"
        val title: String
    )

    private val appContext = context.applicationContext
    private val cache = appContext.getSharedPreferences("hulu_dl_cache", Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "HuluDlTrace"
    }

    fun canHandle(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        return scheme in listOf("hulu", "happyon") ||
            host.contains("hulu") ||
            host.contains("happyon")
    }

    suspend fun resolve(rawUri: Uri): HuluResolved? = withContext(Dispatchers.IO) {
        Log.i(TAG, "1. RAW_URI recibido: $rawUri")

        val parsed = normalizeHuluUri(rawUri)
        if (parsed == null) {
            Log.e(TAG, "2. ERROR: normalizeHuluUri devolvió null para $rawUri")
            return@withContext null
        }
        Log.i(TAG, "2. EXTRAÍDO -> id=${parsed.id} | cacheKey=${parsed.cacheKey} | webUrl=${parsed.webUrl}")

        // 1. Consulta en índice local (0 ms)
        cache.getString(parsed.cacheKey, null)?.let { saved ->
            Log.i(TAG, "3. CACHE HIT (0 ms) -> $saved")
            return@withContext deserialize(saved)
        }

        // 2. Vía A: HTML público de la ficha (/series/<id>)
        val html = FlavorWebNetwork.fetchHtml(parsed.webUrl, acceptLanguage = "ja-JP,ja;q=0.9,en-US;q=0.8")
        Log.d(TAG, "3A. Hulu HTML length=${html?.length ?: 0}")
        val directMeta = html?.let { extractHuluMetadata(it) }
        Log.d(TAG, "3A. DirectMeta=$directMeta")

        // 3. Vía B: Buscador libre (DuckDuckGo HTML) si /watch/ no traía pn-series o falló el HTML
        val finalMeta = directMeta ?: resolveViaFreeSearch(parsed.id).also {
            Log.d(TAG, "3B. SearchMeta (DuckDuckGo)=$it")
        }

        if (finalMeta == null) {
            Log.e(TAG, "4. FALLO: No se pudo extraer título para id=${parsed.id}")
            return@withContext null
        }

        Log.i(TAG, "4. TÍTULO LIMPIO -> title='${finalMeta.title}' year=${finalMeta.year} hintType=${finalMeta.hintType}")

        val config = WatchNextConfigReader.readConfig(
            context = appContext,
            fallbackTmdbKey = "",
            fallbackAddonUrl = ""
        )

        val match = CatalogMatchResolver.resolveToImdb(
            apiKey = config.tmdbKey,
            rawTitle = finalMeta.title,
            hintType = finalMeta.hintType,
            yearHint = finalMeta.year
        )

        if (match == null) {
            Log.e(TAG, "5. FALLO: No se encontró ttXXXXXXX para '${finalMeta.title}'")
            return@withContext null
        }

        val result = HuluResolved(
            imdbId = match.imdbId,
            type = match.mediaType,
            title = match.title
        )

        cache.edit().putString(parsed.cacheKey, serialize(result)).apply()
        Log.i(TAG, "5. ÉXITO -> Guardado en caché: ${parsed.cacheKey} -> $result")
        result
    }

    private data class ParsedHuluLink(
        val id: String,
        val cacheKey: String,
        val webUrl: String
    )

    private data class HuluHtmlMeta(
        val title: String,
        val year: String?,
        val hintType: String? // "movie", "series" o null para que TMDB decida
    )

    private fun normalizeHuluUri(uri: Uri): ParsedHuluLink? {
        val path = uri.path.orEmpty()
        val pnSeries = uri.getQueryParameter("pn-series")?.takeIf { it.isNotBlank() }
        val pathSeriesId = Regex("""/series/([a-zA-Z0-9-]+)""").find(path)?.groupValues?.getOrNull(1)
        val watchId = Regex("""/watch/([a-zA-Z0-9-]+)""").find(path)?.groupValues?.getOrNull(1)
        val fallbackId = path.trimEnd('/').substringAfterLast('/').takeIf { it.isNotBlank() }

        // Priorizar seriesId (de ruta /series/ o query ?pn-series=) porque /watch/ exige login
        val resolvedSeriesId = pathSeriesId ?: pnSeries
        val targetId = resolvedSeriesId ?: watchId ?: fallbackId ?: return null

        val isJp = uri.host?.contains("happyon.jp", ignoreCase = true) == true ||
            uri.host?.contains("hulu.jp", ignoreCase = true) == true ||
            uri.scheme.equals("happyon", ignoreCase = true)

        val baseDomain = if (isJp) "https://hulu.jp" else "https://hulu.com"

        val webUrl = when {
            !resolvedSeriesId.isNullOrBlank() -> "$baseDomain/series/$resolvedSeriesId"
            !watchId.isNullOrBlank() -> "$baseDomain/watch/$watchId"
            else -> "$baseDomain/${path.trimStart('/')}"
        }

        return ParsedHuluLink(
            id = targetId,
            cacheKey = "hulu:$targetId",
            webUrl = webUrl
        )
    }

    private fun extractHuluMetadata(html: String): HuluHtmlMeta? {
        // 1. JSON-LD (distingue Movie vs TVSeries incluso cuando la URL dice /series/)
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

                if (ldName.isNotBlank() && !isGenericHuluTitle(ldName)) {
                    val hintType = when {
                        ldType.equals("Movie", ignoreCase = true) -> "movie"
                        ldType.equals("TVSeries", ignoreCase = true) -> "series"
                        else -> null
                    }
                    return HuluHtmlMeta(title = cleanHuluTitle(ldName), year = ldYear, hintType = hintType)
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

        val decoded = Html.fromHtml(rawTitle, Html.FROM_HTML_MODE_LEGACY).toString()
        if (isGenericHuluTitle(decoded)) return null

        val cleanTitle = cleanHuluTitle(decoded)
        if (cleanTitle.isBlank()) return null

        val hintType = when {
            html.contains("\"@type\":\"Movie\"", ignoreCase = true) -> "movie"
            html.contains("\"@type\":\"TVSeries\"", ignoreCase = true) -> "series"
            else -> null // En hulu.jp /series/ se usa para ambos, mejor dejar que TMDB resuelva
        }

        return HuluHtmlMeta(title = cleanTitle, year = null, hintType = hintType)
    }

    private suspend fun resolveViaFreeSearch(id: String): HuluHtmlMeta? {
        val searchHtml = FlavorWebNetwork.searchFreeWeb("hulu $id") ?: return null
        val matches = Regex(
            """<a[^>]+class=["'][^"']*result__a[^"']*["'][^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        ).findAll(searchHtml)

        for (match in matches) {
            val snippet = match.groupValues.getOrNull(1) ?: continue
            val decoded = Html.fromHtml(snippet, Html.FROM_HTML_MODE_LEGACY).toString().trim()
            if (isGenericHuluTitle(decoded)) continue

            val clean = cleanHuluTitle(decoded)
            if (clean.isNotBlank()) {
                return HuluHtmlMeta(title = clean, year = null, hintType = null)
            }
        }
        return null
    }

    private fun isGenericHuluTitle(raw: String): Boolean {
        val t = raw.trim()
        return t.equals("Hulu", ignoreCase = true) ||
            t.contains("Hulu(フールー)", ignoreCase = true) ||
            t.contains("最新のブラウザにアップグレード") ||
            t.contains("ログイン") ||
            t.contains("Log In", ignoreCase = true)
    }

    private fun cleanHuluTitle(raw: String): String {
        return raw
            .replace(Regex("""^(Watch|Ver|Stream)\s+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""を観る(\s*\|.*)?$"""), "")
            .replace(Regex("""\s*[(（](字幕版|吹替版|字幕／吹替|HD|4K)[)）]"""), "")
            .replace(Regex("""\s*[-|•:]\s*(Hulu\(フールー\)|Hulu|happyon).*$""", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private fun serialize(item: HuluResolved): String =
        JSONObject().apply {
            put("imdbId", item.imdbId)
            put("type", item.type)
            put("title", item.title)
        }.toString()

    private fun deserialize(raw: String): HuluResolved? = try {
        val o = JSONObject(raw)
        HuluResolved(o.getString("imdbId"), o.getString("type"), o.getString("title"))
    } catch (_: Exception) {
        null
    }
}
