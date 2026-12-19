package com.streamnext.tv.data

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class ResolvedTitle(
    val tmdbId: String,
    val imdbId: String? = null,
    val mediaType: String = "movie",
    val title: String = "",
    val year: String? = null
)

data class CachedTitleEntry(
    val key: String,
    val title: String,
    val mediaHint: String, // "movie", "series" o ""
    val resolved: ResolvedTitle,
    val storedAtMs: Long
)

class PersistentMatchCache(
    context: Context,
    private val ttlMs: Long = 24 * 60 * 60 * 1000L,
    private val maxEntries: Int = 128
) {
    private val file = File(context.filesDir, "match_cache_24h.json")
    private val lock = Any()
    private val entries = LinkedHashMap<String, CachedTitleEntry>(maxEntries, 0.75f, true)

    init {
        loadFromDisk()
    }

    fun buildKey(title: String, mediaHint: String = ""): String {
        val norm = title.lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()
        if (norm.isEmpty()) return ""
        val hint = mediaHint.trim().lowercase(Locale.US)
        return if (hint.isEmpty()) norm else "$hint:$norm"
    }

    fun get(title: String, mediaHint: String = ""): CachedTitleEntry? {
        val key = buildKey(title, mediaHint)
        if (key.isEmpty()) return null
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val entry = entries[key] ?: return null
            if (now - entry.storedAtMs > ttlMs) {
                entries.remove(key)
                persistToDisk()
                return null
            }
            return entry
        }
    }

    fun put(title: String, resolved: ResolvedTitle, mediaHint: String = "") {
        val key = buildKey(title, mediaHint)
        if (key.isEmpty()) return
        synchronized(lock) {
            entries[key] = CachedTitleEntry(
                key = key,
                title = title.trim(),
                mediaHint = mediaHint.trim().lowercase(Locale.US),
                resolved = resolved,
                storedAtMs = System.currentTimeMillis()
            )
            while (entries.size > maxEntries) {
                val eldest = entries.keys.firstOrNull() ?: break
                entries.remove(eldest)
            }
            persistToDisk()
        }
    }

    private fun loadFromDisk() {
        if (!file.exists()) return
        try {
            val root = JSONObject(file.readText())
            val now = System.currentTimeMillis()
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val obj = root.optJSONObject(k) ?: continue
                val storedAt = obj.optLong("storedAtMs", 0L)
                if (now - storedAt > ttlMs) continue

                val resolvedObj = obj.optJSONObject("resolved") ?: continue
                val resolved = ResolvedTitle(
                    tmdbId = resolvedObj.optString("tmdbId", ""),
                    imdbId = resolvedObj.optString("imdbId").takeIf { it.isNotBlank() },
                    mediaType = resolvedObj.optString("mediaType", "movie"),
                    title = resolvedObj.optString("title", ""),
                    year = resolvedObj.optString("year", "")
                )
                if (resolved.tmdbId.isBlank()) continue

                entries[k] = CachedTitleEntry(
                    key = k,
                    title = obj.optString("title", k),
                    mediaHint = obj.optString("mediaHint", ""),
                    resolved = resolved,
                    storedAtMs = storedAt
                )
            }
        } catch (_: Exception) {
            // Si el JSON quedó corrupto, arranca limpio sin romper el overlay
        }
    }

    private fun persistToDisk() {
        try {
            val root = JSONObject()
            for ((k, e) in entries) {
                val resolvedObj = JSONObject()
                    .put("tmdbId", e.resolved.tmdbId)
                    .put("imdbId", e.resolved.imdbId ?: "")
                    .put("mediaType", e.resolved.mediaType)
                    .put("title", e.resolved.title)
                    .put("year", e.resolved.year)

                val item = JSONObject()
                    .put("title", e.title)
                    .put("mediaHint", e.mediaHint)
                    .put("storedAtMs", e.storedAtMs)
                    .put("resolved", resolvedObj)
                root.put(k, item)
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString())
                tmp.delete()
            }
        } catch (_: Exception) {
            // Ignorar fallos puntuales de escritura en TV
        }
    }
}
