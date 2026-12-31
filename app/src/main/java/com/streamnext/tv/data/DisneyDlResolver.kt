package com.streamnext.tv.data

import android.content.Context
import android.net.Uri
import android.text.Html
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

class DisneyDlResolver(context: Context) : FlavorDlResolver {

    private val appContext = context.applicationContext
    private val cache = appContext.getSharedPreferences("disney_dl_cache", Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "DisneyDlTrace"
    }

    override fun canHandle(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        return scheme == "disneyplus" || host.contains("disneyplus")
    }

    override suspend fun resolve(rawUri: Uri): DlResolvedMedia? = withContext(Dispatchers.IO) {
        Log.i(TAG, "1. RAW_URI recibido: $rawUri")

        val parsed = normalizeDisneyUri(rawUri)
        if (parsed == null) {
            Log.e(TAG, "2. ERROR: normalizeDisneyUri devolvió null para $rawUri")
            return@withContext null
        }
        Log.i(TAG, "2. EXTRAÍDO -> entityId=${parsed.entityId} | cacheKey=${parsed.cacheKey} | webUrl=${parsed.webUrl}")

        // 1. Consulta en índice local (0 ms)
        cache.getString(parsed.cacheKey, null)?.let { saved ->
            Log.i(TAG, "3. CACHE HIT (0 ms) -> $saved")
            return@withContext deserialize(saved)
        }

        // 2. Vía A: HTML directo de la ficha pública de Disney+
        val html = FlavorWebNetwork.fetchHtml(parsed.webUrl)
        Log.d(TAG, "3A. Disney+ HTML length=${html?.length ?: 0}")
        val directMeta = html?.let { extractDisneyMetadata(it) }
        Log.d(TAG, "3A. DirectMeta=$directMeta")

        // 3. Vía B (else): Búsqueda con palabra clave "disney plus "
        val finalMeta = if (directMeta != null) {
            directMeta
        } else {
            val searchMeta = resolveViaDisneySearch(parsed.entityId, parsed.cleanUuid)
            Log.d(TAG, "3B. SearchMeta (DuckDuckGo)=$searchMeta")
            searchMeta
        }

        if (finalMeta == null) {
            Log.e(TAG, "4. FALLO: No se pudo sacar título ni por Disney+ directo ni por buscador (entityId=${parsed.entityId})")
            return@withContext null
        }

        Log.i(TAG, "4. TÍTULO LIMPIO -> title='${finalMeta.title}' year=${finalMeta.year} isSeries=${finalMeta.isSeries}")

        // 4. Lee la API key de TMDb desde WatchNextConfigReader y resuelve el ttXXXXXXX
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

    private data class ParsedDisneyLink(
        val webUrl: String,
        val cacheKey: String,
        val entityId: String,
        val cleanUuid: String
    )

    private data class DisneyHtmlMeta(
        val title: String,
        val year: String?,
        val isSeries: Boolean
    )

    private fun normalizeDisneyUri(uri: Uri): ParsedDisneyLink? {
        val path = uri.path.orEmpty()
        val full = uri.toString()

        // Captura "entity-9d03c2bb-57d8-4206-adc2-4fc4aa7a9b44" o el UUID directamente
        val uuidMatch = Regex("""([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})""")
            .find(full)?.groupValues?.getOrNull(1)

        val rawSegment = path.trimEnd('/').substringAfterLast('/').takeIf { it.isNotBlank() }
            ?: uuidMatch
            ?: return null

        val cleanUuid = uuidMatch ?: rawSegment.removePrefix("entity-")
        val entityId = if (rawSegment.startsWith("entity-")) rawSegment else "entity-$cleanUuid"

        val cleanPath = if (path.isNotBlank()) path.trimStart('/') else "browse/$entityId"
        val webUrl = Uri.Builder()
            .scheme("https")
            .authority("www.disneyplus.com")
            .appendEncodedPath(cleanPath)
            .build()
            .toString()

        val cacheKey = "disney:$cleanUuid"
        return ParsedDisneyLink(
            webUrl = webUrl,
            cacheKey = cacheKey,
            entityId = entityId,
            cleanUuid = cleanUuid
        )
    }

    private fun resolveViaDisneySearch(entityId: String, cleanUuid: String): DisneyHtmlMeta? {
        // Primero busca con "disneyplus entity-<uuid>" y si no, solo con el UUID
        val queries = listOf("disneyplus $entityId", "disney plus $cleanUuid")
        for (q in queries) {
            val found = queryDuckDuckGo(q)
            if (found != null) return found
        }
        return null
    }

    private fun queryDuckDuckGo(query: String): DisneyHtmlMeta? {
        return try {
            val ddgUrl = Uri.Builder()
                .scheme("https")
                .authority("https://duckduckgo.com")
                .appendPath("html")
                .appendPath("")
                .appendQueryParameter("q", query)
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

                if (isGenericDisneyTitle(decoded)) continue

                val clean = cleanDisneyTitle(decoded)
                if (clean.isNotBlank()) {
                    val isSeries = decoded.contains("Season", ignoreCase = true) ||
                        decoded.contains("Temporada", ignoreCase = true) ||
                        decoded.contains("シーズン") ||
                        searchHtml.contains("/series/", ignoreCase = true)
                    return DisneyHtmlMeta(title = clean, year = null, isSeries = isSeries)
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun extractDisneyMetadata(html: String): DisneyHtmlMeta? {
        // 1. JSON-LD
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
                if (ldName.isNotBlank() && !isGenericDisneyTitle(ldName)) {
                    val isSeries = ldType.equals("TVSeries", ignoreCase = true)
                    return DisneyHtmlMeta(title = cleanDisneyTitle(ldName), year = ldYear, isSeries = isSeries)
                }
            } catch (_: Exception) { }
        }

        // 2. og:title o <title>
        val rawTitle = Regex(
            """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.getOrNull(1)
            ?: Regex("""<title>(.*?)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
            ?: return null

        val decoded = Html.fromHtml(rawTitle, Html.FROM_HTML_MODE_LEGACY).toString()
        if (isGenericDisneyTitle(decoded)) {
            return null // Fuerza entrar al else (búsqueda)
        }

        val cleanTitle = cleanDisneyTitle(decoded)
        if (cleanTitle.isBlank()) return null

        val isSeries = html.contains("\"@type\":\"TVSeries\"", ignoreCase = true) ||
            html.contains("content=\"video.tv_show\"", ignoreCase = true) ||
            html.contains("Season 1", ignoreCase = true) ||
            html.contains("Temporada 1", ignoreCase = true) ||
            html.contains("シーズン1")

        return DisneyHtmlMeta(title = cleanTitle, year = null, isSeries = isSeries)
    }

    private fun isGenericDisneyTitle(raw: String): Boolean {
        val t = raw.trim()
        return t.equals("Disney+", ignoreCase = true) ||
               t.equals("Disney Plus", ignoreCase = true) ||
               t.contains("Stream Movies, TV Shows", ignoreCase = true) ||
               t.contains("Movies and Shows", ignoreCase = true) ||
               t.contains("Log In", ignoreCase = true) ||
               t.contains("Iniciar sesión", ignoreCase = true) ||
               t.contains("ログイン") ||
               t.contains("ディズニープラス公式")
     }
     private fun cleanDisneyTitle(raw: String): String {
         return raw
               .replace(Regex("""^(Watch|Ver|Stream|劇場版)\s*""", RegexOption.IGNORE_CASE), "")
               .replace(Regex("""を観る(\s*|.)?$"""), "")
               .replace(Regex("""\s[-|•:]\s*(Disney+|Disney Plus|ディズニープラス).$""", RegexOption.IGNORE_CASE), "")
               .replace(Regex("""\s|\sFull\s+(Movie|Series|Episodes).$""", RegexOption.IGNORE_CASE), "")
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
