package com.streamnext.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class NormalizedQuery(
    val explicitId: String? = null,
    val searchQuery: String? = null,
    val platformHint: String? = null,
    val rawError: String? = null
)

private object InputNormalizer {
    private val OPAQUE_SEGMENTS = setOf(
        "watch", "dp", "gp", "video", "title", "detail", "Details",
        "browse", "genre", "play", "player", "s", "en", "es", "es-419", "us"
    )

    fun normalize(rawInput: String): NormalizedQuery {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return NormalizedQuery(rawError = "Entrada vacía")
        }

        val isUrl = trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)

        if (!isUrl) {
            val cleaned = TitleMatcher.cleanTitle(trimmed)
            return if (cleaned.isNotEmpty()) {
                NormalizedQuery(searchQuery = cleaned)
            } else {
                NormalizedQuery(rawError = "Título vacío")
            }
        }

        val uri = java.net.URI(trimmed)
        val host = uri.host.orEmpty().lowercase()
        val platform = when {
            "amazon." in host || "primevideo." in host -> "prime"
            "netflix." in host -> "netflix"
            "disneyplus." in host -> "disney"
            "max.com" in host || "hbomax." in host -> "max"
            else -> host.removePrefix("www.")
        }

        val segments = uri.path.orEmpty()
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        // 1. Buscar un candidato con palabras o guiones (ej. "dragon-ball-super-123")
        val slugCandidate = segments.lastOrNull { seg ->
            seg !in OPAQUE_SEGMENTS &&
                !seg.matches(Regex("""^[A-Za-z0-9_-]{12,}$""")) && // evita IDs opacos largos
                (seg.contains('-') || seg.contains('_') || seg.any { it.isLetter() })
        }

        if (slugCandidate != null) {
            val titleFromSlug = slugCandidate
                .replace(Regex("""[-_]+"""), " ")
                .replace(Regex("""\b[a-z0-9]{8,}\b""", RegexOption.IGNORE_CASE), " ")
                .let { TitleMatcher.cleanTitle(it) }

            if (titleFromSlug.length >= 2) {
                return NormalizedQuery(
                    searchQuery = titleFromSlug,
                    platformHint = platform
                )
            }
        }

        // 2. Revisar query params típicos (?q=, ?title=, ?search=)
        val queryPairs = uri.rawQuery.orEmpty().split('&')
        for (pair in queryPairs) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val key = pair.substring(0, idx).lowercase()
            if (key in setOf("q", "query", "title", "search", "name")) {
                val decoded = java.net.URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                val cleaned = TitleMatcher.cleanTitle(decoded)
                if (cleaned.isNotEmpty()) {
                    return NormalizedQuery(searchQuery = cleaned, platformHint = platform)
                }
            }
        }

        return NormalizedQuery(
            platformHint = platform,
            rawError = "No se pudo extraer un título desde el enlace de $platform"
        )
    }
}


data class ResolvedTitle(
    val tmdbId: String,
    val imdbId: String?,
    val mediaType: String, // "movie" o "series"
    val title: String = "",
    val year: String = ""
)

private data class TmdbCandidate(
    val title: String,
    val year: String,
    val mediaType: String, // "movie" o "tv"
    val tmdbId: Long,
    val popularity: Double
)

private object MatchCache {
    private const val TTL_MS = 24 * 60 * 60 * 1000L
    private const val MAX_ENTRIES = 32

    private data class Entry(val match: ResolvedTitle, val storedAt: Long)

    private val cache = LinkedHashMap<String, Entry>(MAX_ENTRIES, 0.75f, true)

    @Synchronized
    fun get(title: String): ResolvedTitle? {
        val key = TitleMatcher.normalizedTitle(title)
        if (key.isEmpty()) return null
        val entry = cache[key] ?: return null
        if (System.currentTimeMillis() - entry.storedAt > TTL_MS) {
            cache.remove(key)
            return null
        }
        return entry.match
    }

    @Synchronized
    fun put(title: String, match: ResolvedTitle) {
        val key = TitleMatcher.normalizedTitle(title)
        if (key.isEmpty()) return
        cache[key] = Entry(match, System.currentTimeMillis())
        while (cache.size > MAX_ENTRIES) {
            val eldest = cache.keys.firstOrNull() ?: break
            cache.remove(eldest)
        }
    }

private fun cacheKey(title: String, mediaHint: String = ""): String {
        val norm = TitleMatcher.normalizedTitle(title)
        if (norm.isEmpty()) return ""
        return if (mediaHint.isBlank()) norm else "$mediaHint:$norm"
    }

    @Synchronized
    fun get(title: String, mediaHint: String = ""): ResolvedTitle? {
        val key = cacheKey(title, mediaHint)
        if (key.isEmpty()) return null
        val entry = cache[key] ?: return null
        if (System.currentTimeMillis() - entry.storedAt > TTL_MS) {
            cache.remove(key)
            return null
        }
        return entry.match
    }

    @Synchronized
    fun put(title: String, match: ResolvedTitle, mediaHint: String = "") {
        val key = cacheKey(title, mediaHint)
        if (key.isEmpty()) return
        cache[key] = Entry(match, System.currentTimeMillis())
        while (cache.size > MAX_ENTRIES) {
            val eldest = cache.keys.firstOrNull() ?: break
            cache.remove(eldest)
        }
    }

}

private object TitleMatcher {
    private val YEAR_REGEX = Regex("""(?<!\d)((?:19|20)\d{2})(?!\d)""")

    fun cleanTitle(raw: String): String =
        raw.replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("""\[[^]]*]"""), " ")
            .replace(Regex("""\((?:19|20)\d{2}\)"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    fun extractYear(raw: String): String = YEAR_REGEX.find(raw)?.groupValues?.get(1).orEmpty()

    fun normalizedTitle(raw: String): String =
        cleanTitle(raw)
            .lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()

    fun chooseBest(rawQuery: String, candidates: List<TmdbCandidate>): TmdbCandidate? {
        val usable = candidates.filter {
            (it.mediaType == "movie" || it.mediaType == "tv") &&
                normalizedTitle(it.title).isNotEmpty() &&
                it.tmdbId > 0
        }
        if (usable.isEmpty()) return null

        val queryYear = extractYear(rawQuery)
        val queryTitle = cleanTitle(rawQuery)
        return usable.maxByOrNull { score(queryTitle, queryYear, it) }
    }

    private fun score(queryTitle: String, queryYear: String, candidate: TmdbCandidate): Int {
        val query = normalizedTitle(queryTitle)
        val title = normalizedTitle(candidate.title)
        if (query.isEmpty() || title.isEmpty()) return Int.MIN_VALUE

        var result = when {
            query == title -> 1000
            title.contains(query) || query.contains(title) -> 650
            else -> 250 * tokenOverlap(query, title)
        }
        if (queryYear.isNotEmpty() && queryYear == candidate.year) result += 220
        if (candidate.popularity > 0) result += minOf(50, candidate.popularity.toInt())
        return result
    }

    private fun tokenOverlap(a: String, b: String): Int {
        val left = a.split(" ").toSet()
        return b.split(" ").count { it.length > 1 && it in left }
    }
}

class SingleAddonResolver(
    private val addonBaseUrl: String,
    private val tmdbKey: String = ""
) {

    fun extractTmdbId(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val episodeColonMatch = Regex("""(?:tmdb:)?(\d+:\d+:\d+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (episodeColonMatch != null) return episodeColonMatch.groupValues[1]

        val tvEpisodePathMatch = Regex("""/(?:tv|series)/(\d+)/season/(\d+)/episode/(\d+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (tvEpisodePathMatch != null) {
            val (showId, season, ep) = tvEpisodePathMatch.destructured
            return "$showId:$season:$ep"
        }

        val paramMatch = Regex("""(?:tmdb_?id|id)[=:](\d+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (paramMatch != null) return paramMatch.groupValues[1]

        val tmdbPrefixMatch = Regex("""tmdb[:/](\d+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (tmdbPrefixMatch != null) return tmdbPrefixMatch.groupValues[1]

        val pathMatch = Regex("""/(?:movie|tv|series)/(\d+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (pathMatch != null) return pathMatch.groupValues[1]

        val numericMatch = Regex("""\b(\d{1,9})\b""").find(trimmed)
        return numericMatch?.groupValues?.get(1)
    }

private fun parseTmdbResults(results: JSONArray, endpointType: String): List<TmdbCandidate> {
        val candidates = mutableListOf<TmdbCandidate>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val mType = when (endpointType) {
                "movie" -> "movie"
                "tv" -> "tv"
                else -> item.optString("media_type", "")
            }
            if (mType != "movie" && mType != "tv") continue

            val titleKey = if (mType == "movie") "title" else "name"
            val dateKey = if (mType == "movie") "release_date" else "first_air_date"
            val title = item.optString(titleKey, "").trim()
            val id = item.optLong("id", -1L)
            if (title.isNotEmpty() && id > 0) {
                val date = item.optString(dateKey, "")
                val year = if (date.length >= 4) date.substring(0, 4) else ""
                candidates.add(
                    TmdbCandidate(
                        title = title,
                        year = year,
                        mediaType = mType,
                        tmdbId = id,
                        popularity = item.optDouble("popularity", 0.0)
                    )
                )
            }
        }
        return candidates
    }


suspend fun resolveFromTitleOrId(rawInput: String): Result<ResolvedTitle> =
    withContext(Dispatchers.IO) {
        runCatching {
            val clean = rawInput.trim()
            val normalized = InputNormalizer.normalize(clean)

            // 1. Si ya viene un ID explícito (tmdb:123, 123:1:1, /tv/..., etc.)
            normalized.explicitId?.let { explicitId ->
                val mediaType = if (explicitId.contains(":")) "series" else "movie"
                val baseId = explicitId.substringBefore(":")
                val imdbId = if (tmdbKey.isNotBlank()) {
                    fetchImdbId(baseId, if (mediaType == "series") "tv" else "movie")
                } else null
                return@runCatching ResolvedTitle(explicitId, imdbId, mediaType)
            }

            // 2. Si era una URL sin título legible, cortar antes de llamar a TMDb
            if (normalized.rawError != null || normalized.searchQuery.isNullOrBlank()) {
                error(normalized.rawError ?: "No se pudo resolver el enlace")
            }

            val queryTitle = normalized.searchQuery
            val cacheHint = normalized.platformHint.orEmpty()

            // 3. Caché separada por pista/tipo para no mezclar series y películas
            MatchCache.get(queryTitle, cacheHint)?.let { return@runCatching it }

            if (tmdbKey.length < 10) {
                error("Falta configurar una TMDb API Key válida en YT-WatchNext")
            }

            // Fase 2 (siguiente): aquí entra la cascada multi -> tv/movie -> fallback
            val encodedQuery = URLEncoder.encode(queryTitle, StandardCharsets.UTF_8.name())
            val encodedKey = URLEncoder.encode(tmdbKey.trim(), StandardCharsets.UTF_8.name())
            val searchBody = httpGet(
                "https://api.themoviedb.org/3/search/multi?api_key=$encodedKey&query=$encodedQuery&include_adult=false"
            )
            val results = JSONObject(searchBody).optJSONArray("results")
                ?: error("TMDb no devolvió resultados para \"$queryTitle\"")

            val candidates = parseTmdbResults(results, "multi")
            val selected = TitleMatcher.chooseBest(queryTitle, candidates)
                ?: error("No se encontró película o serie en TMDb para \"$queryTitle\"")

            val imdbId = fetchImdbId(selected.tmdbId.toString(), selected.mediaType)
            val streamMediaType = if (selected.mediaType == "tv") "series" else "movie"
            val finalId = if (streamMediaType == "series") "${selected.tmdbId}:1:1" else selected.tmdbId.toString()

            val resolved = ResolvedTitle(
                tmdbId = finalId,
                imdbId = imdbId,
                mediaType = streamMediaType,
                title = selected.title,
                year = selected.year
            )
            MatchCache.put(queryTitle, resolved, cacheHint)
            resolved
        }
    }

    private fun fetchImdbId(tmdbNumericId: String, tmdbMediaType: String): String? {
        return try {
            val encodedKey = URLEncoder.encode(tmdbKey.trim(), StandardCharsets.UTF_8.name())
            val body = httpGet(
                "https://api.themoviedb.org/3/$tmdbMediaType/$tmdbNumericId/external_ids?api_key=$encodedKey"
            )
            val imdb = JSONObject(body).optString("imdb_id", "").trim()
            if (imdb.matches(Regex("""tt\d+"""))) imdb else null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchStreams(
        tmdbId: String,
        mediaType: String,
        imdbId: String? = null
    ): Result<List<AddonStream>> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (addonBaseUrl.isBlank() || addonBaseUrl.contains("ejemplo.local")) {
                    error("Configura primero la URL del addon en YT-WatchNext")
                }

                val cleanBase = addonBaseUrl
                    .trimEnd('/')
                    .removeSuffix("/manifest.json")

                val normalizedId = tmdbId.trim()
                val episodeSuffix = if (normalizedId.contains(":")) {
                    ":" + normalizedId.substringAfter(":")
                } else {
                    ""
                }

                val candidates = buildList {
                    if (!imdbId.isNullOrBlank()) {
                        add("$imdbId$episodeSuffix")
                    }
                    if (!normalizedId.startsWith("tmdb:", ignoreCase = true) &&
                        !normalizedId.startsWith("tt", ignoreCase = true)
                    ) {
                        add("tmdb:$normalizedId")
                    }
                    add(normalizedId)
                }.distinct()

                var lastError = ""
                for (candidateId in candidates) {
                    val endpoint = "$cleanBase/stream/$mediaType/$candidateId.json"
                    val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 8000
                        readTimeout = 8000
                        setRequestProperty("Accept", "application/json")
                    }

                    try {
                        val code = connection.responseCode
                        if (code in 200..299) {
                            val body = connection.inputStream.bufferedReader().use { it.readText() }
                            return@runCatching parseStreamsJson(body)
                        }
                        lastError = "HTTP $code en /stream/$mediaType/$candidateId.json"
                    } finally {
                        connection.disconnect()
                    }
                }

                error(lastError.ifBlank { "No se encontraron streams en el addon" })
            }
        }

    private fun httpGet(address: String): String {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 10000
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = connection.responseCode
            if (code !in 200..299) {
                error("TMDb HTTP $code")
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun parseStreamsJson(rawJson: String): List<AddonStream> {
        val root = JSONObject(rawJson)
        val streamsArray: JSONArray = root.optJSONArray("streams") ?: return emptyList()
        val result = mutableListOf<AddonStream>()

        for (i in 0 until streamsArray.length()) {
            val obj = streamsArray.optJSONObject(i) ?: continue
            val streamUrl = obj.optString("url").trim()
            if (streamUrl.isEmpty()) continue

            val name = obj.optString("name").trim()
            val title = obj.optString("title").trim()
            val displayTitle = when {
                title.isNotEmpty() && name.isNotEmpty() -> "$name · $title"
                title.isNotEmpty() -> title
                name.isNotEmpty() -> name
                else -> "Stream ${i + 1}"
            }

            val quality = when {
                displayTitle.contains("2160p", true) || displayTitle.contains("4k", true) -> "4K"
                displayTitle.contains("1080p", true) -> "1080p"
                displayTitle.contains("720p", true) -> "720p"
                else -> "HD"
            }

            result.add(
                AddonStream(
                    id = obj.optString("infoHash").ifBlank { "stream-$i" },
                    title = displayTitle,
                    quality = quality,
                    url = streamUrl
                )
            )
        }
        return result
    }
}
