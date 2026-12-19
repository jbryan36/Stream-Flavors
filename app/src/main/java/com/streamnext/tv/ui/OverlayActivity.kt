package com.streamnext.tv.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnext.tv.R
import com.streamnext.tv.data.AddonStream
import com.streamnext.tv.data.LaunchTest
import com.streamnext.tv.data.ResolvedTitle
import com.streamnext.tv.data.SingleAddonResolver
import com.streamnext.tv.data.WatchNextConfigReader
import com.streamnext.tv.player.PlayerActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class OverlayActivity : FragmentActivity() {

    private val tempAddonUrl = "https://addon-unico-ejemplo.local"

    private val resolver by lazy {
        val config = WatchNextConfigReader.readConfig(
            context = this,
            fallbackTmdbKey = "",
            fallbackAddonUrl = tempAddonUrl
        )
        SingleAddonResolver(
            addonBaseUrl = config.addonUrl,
            tmdbKey = ""
        )
    }

    private val _uiState = MutableStateFlow(StreamUiState())
    val uiState: StateFlow<StreamUiState> = _uiState

    private lateinit var statusChip: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var sourcesRecyclerView: RecyclerView
    private lateinit var playButton: Button
    private lateinit var sourceAdapter: SourceAdapter

    private data class CompanionHit(
        val title: String,
        val hintType: String?,
        val year: String?,
        val tmdbId: String,
        val imdbId: String?,
        val mediaType: String,
        val verified: Boolean,
        val lastSeenAt: Long
    )

    private data class ResolvedCacheEntry(
        val resolved: ResolvedTitle,
        val streams: List<AddonStream>,
        val cachedAtMs: Long
    )

    companion object {
        private const val COMPANION_URI = "content://com.next.companion.cache/latest"
        private const val COMPANION_MAX_AGE_MS = 20_000L
        private const val STREAM_CACHE_TTL_MS = 15 * 60_000L
        private const val TAG = "StreamNextAddon"
        const val EXTRA_SIMULATE_SEQUENCE = "com.streamnext.tv.EXTRA_SIMULATE_SEQUENCE"
        const val EXTRA_LAUNCH_TEST = "com.streamnext.tv.EXTRA_LAUNCH_TEST"

        private val resolvedCache = LinkedHashMap<String, ResolvedCacheEntry>(64, 0.75f, true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_stream_sidebar)

        statusChip = findViewById(R.id.tv_status_chip)
        statusSubtitle = findViewById(R.id.tv_status_subtitle)
        sourcesRecyclerView = findViewById(R.id.rv_sources)
        playButton = findViewById(R.id.btn_play)

        sourceAdapter = SourceAdapter { selectedItem ->
            _uiState.value = _uiState.value.copy(
                selectedSourceId = selectedItem.id,
                statusDetail = "Seleccionado: ${selectedItem.quality} · ${selectedItem.sourceName}"
            )
        }

        sourcesRecyclerView.layoutManager = LinearLayoutManager(this)
        sourcesRecyclerView.adapter = sourceAdapter

        playButton.setOnClickListener {
            val current = _uiState.value
            val chosen = current.sources.firstOrNull { it.id == current.selectedSourceId }
                ?: current.sources.firstOrNull()

            if (current.isPlayEnabled && chosen != null) {
                val playerIntent = Intent(this, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_STREAM_URL, chosen.streamUrl)
                    putExtra(PlayerActivity.EXTRA_STREAM_TITLE, chosen.releaseTitle)
                }
                startActivity(playerIntent)
            }
        }

        observeState()

        lifecycleScope.launch {
            routeIncomingIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        lifecycleScope.launch {
            routeIncomingIntent(intent)
        }
    }

    private suspend fun routeIncomingIntent(incoming: Intent?) {
        val dataUri = incoming?.data
        val rawData = incoming?.dataString.orEmpty()
        val extraTitle = incoming?.getStringExtra(Intent.EXTRA_TITLE)?.trim().orEmpty()

        Log.d(TAG, "onCreate/onNewIntent data=$rawData extras=${incoming?.extras?.keySet()}")

        // 1. PRIORIDAD: stremio:///detail/... (desde LaunchStreamNext o terminal)
        if (dataUri != null && dataUri.scheme.equals("stremio", ignoreCase = true)) {
            val segments = dataUri.pathSegments
            val mediaType = segments.getOrNull(1)?.lowercase() ?: "series"
            val fullId = segments.getOrNull(3) ?: segments.getOrNull(2).orEmpty()
            val imdbOnly = fullId.substringBefore(":").trim()

            if (imdbOnly.startsWith("tt", ignoreCase = true)) {
                val resolvedId = if (mediaType == "series" && !fullId.contains(":")) {
                    "$imdbOnly:1:1"
                } else {
                    fullId
                }

                Log.d(TAG, "Entrada STREMIO_URI -> type=$mediaType id=$resolvedId title=$extraTitle")
                loadStreamsFromCompanionHit(
                    CompanionHit(
                        title = extraTitle.ifBlank { imdbOnly },
                        hintType = mediaType,
                        year = null,
                        tmdbId = "",
                        imdbId = resolvedId,
                        mediaType = mediaType,
                        verified = true,
                        lastSeenAt = System.currentTimeMillis()
                    )
                )
                return
            }
        }

        // 2. RESPALDO (Método 4): Resolver desde Companion / deep link nativo
        Log.d(TAG, "Entrada NATIVE_DEEPLINK (Método 4) -> data=$rawData")
        val hit = resolveCompanionInput(incoming)
        if (hit == null || hit.title.isBlank()) {
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.ERROR,
                badgeText = "Error",
                statusDetail = "Sin título en el Intent ni en Next Companion.",
                isPlayEnabled = false
            )
            return
        }
        loadStreamsFromCompanionHit(hit)
    }

    private suspend fun resolveCompanionInput(intent: Intent?): CompanionHit? {
        val fromExtras = intent?.let { extractTitleFromExtras(it) }.orEmpty()
        val dataStr = intent?.dataString.orEmpty()
        val isOpaqueUrl = dataStr.contains("watch.amazon.", ignoreCase = true) ||
            dataStr.contains("netflix.com/", ignoreCase = true)

        val directTitle = when {
            fromExtras.isNotBlank() -> fromExtras
            !isOpaqueUrl && dataStr.isNotBlank() -> dataStr.trim()
            else -> ""
        }

        _uiState.value = StreamUiState(
            badgeType = StatusBadgeType.LOADING,
            badgeText = "Cargando",
            statusDetail = "Esperando companeon",
            isPlayEnabled = false
        )

        val delaysMs = listOf(0L, 300L, 600L)
        for (delayMs in delaysMs) {
            if (delayMs > 0L) delay(delayMs)
            val hit = queryCompanionLatest()
            if (hit != null && hit.title.isNotBlank()) {
                _uiState.value = _uiState.value.copy(
                    badgeType = StatusBadgeType.LOADING,
                    badgeText = "Cargando",
                    statusDetail = "Título encontrado: ${hit.title}"
                )
                return hit
            }
        }

        return if (directTitle.isNotBlank()) {
            CompanionHit(
                title = directTitle,
                hintType = null,
                year = null,
                tmdbId = "",
                imdbId = null,
                mediaType = "movie",
                verified = false,
                lastSeenAt = System.currentTimeMillis()
            )
        } else {
            null
        }
    }

    private suspend fun runNarutoLaunchTest() {
        _uiState.value = StreamUiState(
            badgeType = StatusBadgeType.LOADING,
            badgeText = "Cargando",
            statusDetail = "Simulando secuencia Naruto...",
            isPlayEnabled = false
        )
        delay(300L)

        val addonUrl = WatchNextConfigReader.readConfig(
            context = this,
            fallbackTmdbKey = "",
            fallbackAddonUrl = tempAddonUrl
        ).addonUrl

        Log.d(TAG, "LaunchTest Naruto -> addonUrl=$addonUrl")

        val result: Result<LaunchTest.TestResult> = LaunchTest.runNarutoTest(addonBaseUrl = addonUrl)
        result
            .onSuccess { test: LaunchTest.TestResult ->
                Log.d(
                    TAG,
                    "LaunchTest OK -> idUsed=${test.idUsed} mediaType=${test.mediaType} streams=${test.streams.size}"
                )
                if (test.streams.isEmpty()) {
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.ERROR,
                        badgeText = "Error",
                        statusDetail = "LaunchTest sin streams (${test.idUsed}).",
                        isPlayEnabled = false
                    )
                    return@onSuccess
                }
                val mapped = mapStreams(test.streams, test.mediaType)
                _uiState.value = StreamUiState(
                    badgeType = StatusBadgeType.READY,
                    badgeText = "Ready",
                    statusDetail = "Naruto: ${mapped.size} fuentes (${test.idUsed})",
                    sources = mapped,
                    selectedSourceId = mapped.first().id,
                    isPlayEnabled = true
                )
            }
            .onFailure { err: Throwable ->
                Log.e(TAG, "LaunchTest FAIL -> ${err.message}", err)
                _uiState.value = StreamUiState(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "Error",
                    statusDetail = err.message ?: "Error en LaunchTest.",
                    isPlayEnabled = false
                )
            }
    }

    private fun extractTitleFromExtras(intent: Intent): String {
        val extras = intent.extras ?: return ""
        val titleKeys = listOf(
            Intent.EXTRA_TITLE,
            Intent.EXTRA_SUBJECT,
            Intent.EXTRA_TEXT,
            "screen_title",
            "title",
            "name",
            "media_title",
            "android.media.metadata.TITLE"
        )
        for (key in titleKeys) {
            val value = extras.getString(key)?.trim()
            if (!value.isNullOrEmpty() && !value.startsWith("http", ignoreCase = true)) {
                return value
            }
        }
        return ""
    }

    private fun queryCompanionLatest(): CompanionHit? {
        return try {
            val uri = Uri.parse(COMPANION_URI)
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null

                fun colStr(name: String): String {
                    val idx = cursor.getColumnIndex(name)
                    return if (idx >= 0) cursor.getString(idx)?.trim().orEmpty() else ""
                }

                val title = colStr("title")
                if (title.length < 2) return null

                val seenIdx = cursor.getColumnIndex("last_seen_at")
                val lastSeenAt = if (seenIdx >= 0) cursor.getLong(seenIdx) else 0L
                val now = System.currentTimeMillis()
                if (lastSeenAt <= 0L || (now - lastSeenAt) > COMPANION_MAX_AGE_MS) return null

                val verifiedIdx = cursor.getColumnIndex("tmdb_verified")
                val verified = verifiedIdx >= 0 && cursor.getInt(verifiedIdx) == 1

                CompanionHit(
                    title = title,
                    hintType = colStr("hint_type").ifBlank { null },
                    year = colStr("year").ifBlank { null },
                    tmdbId = colStr("tmdb_id"),
                    imdbId = colStr("imdb_id").takeIf { it.isNotBlank() },
                    mediaType = colStr("media_type"),
                    verified = verified,
                    lastSeenAt = lastSeenAt
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            uiState.collect { state ->
                renderStatusChip(state.badgeType, state.badgeText)
                statusSubtitle.text = state.statusDetail
                sourceAdapter.submitList(state.sources, state.selectedSourceId)

                playButton.isEnabled = state.isPlayEnabled
                playButton.alpha = if (state.isPlayEnabled) 1.0f else 0.45f

                if (state.isPlayEnabled) {
                    playButton.requestFocus()
                }
            }
        }
    }

    private fun renderStatusChip(type: StatusBadgeType, text: String) {
        statusChip.visibility = View.VISIBLE
        statusChip.text = text

        when (type) {
            StatusBadgeType.LOADING -> {
                statusChip.isActivated = false
                statusChip.isPressed = false
                statusChip.setTextColor(0xFF93C5FD.toInt())
            }
            StatusBadgeType.READY -> {
                statusChip.isActivated = true
                statusChip.isPressed = false
                statusChip.setTextColor(0xFF6EE7B7.toInt())
            }
            StatusBadgeType.ERROR -> {
                statusChip.isActivated = false
                statusChip.isPressed = true
                statusChip.setTextColor(0xFFFCA5A5.toInt())
            }
        }
    }

    private fun loadStreamsFromCompanionHit(hit: CompanionHit) {
        val mediaType = hit.mediaType.ifBlank { hit.hintType ?: "movie" }
        val cacheKey = "${mediaType}:${hit.imdbId ?: hit.tmdbId.ifBlank { hit.title.lowercase() }}"
        val now = System.currentTimeMillis()

        val cached = synchronized(resolvedCache) { resolvedCache[cacheKey] }
        if (cached != null && (now - cached.cachedAtMs) <= STREAM_CACHE_TTL_MS && cached.streams.isNotEmpty()) {
            val mapped = mapStreams(cached.streams, cached.resolved.mediaType)
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.READY,
                badgeText = "Ready",
                statusDetail = "${mapped.size} fuentes listas (caché) · ${hit.title}",
                sources = mapped,
                selectedSourceId = mapped.first().id,
                isPlayEnabled = true
            )
            return
        }

        val hasIds = !hit.imdbId.isNullOrBlank() || hit.tmdbId.isNotBlank()
        if (!hasIds) {
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.ERROR,
                badgeText = "Error",
                statusDetail = "Companion aún no resolvió ID para '${hit.title}'.",
                isPlayEnabled = false
            )
            return
        }

        val resolved = ResolvedTitle(
            tmdbId = hit.tmdbId,
            imdbId = hit.imdbId,
            mediaType = mediaType,
            title = hit.title
        )

        lifecycleScope.launch {
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.LOADING,
                badgeText = "Cargando",
                statusDetail = "Consultando addon para ${hit.title} ($mediaType)...",
                isPlayEnabled = false
            )

            Log.d(
                TAG,
                "fetchStreams -> title=${hit.title} mediaType=$mediaType tmdbId=${resolved.tmdbId} imdbId=${resolved.imdbId}"
            )

            val result = resolver.fetchStreams(
                tmdbId = resolved.tmdbId,
                mediaType = resolved.mediaType,
                imdbId = resolved.imdbId
            )

            result.onSuccess { fetched ->
                if (fetched.isEmpty()) {
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.ERROR,
                        badgeText = "Error",
                        statusDetail = "El addon no devolvió streams para ${hit.title}.",
                        isPlayEnabled = false
                    )
                } else {
                    synchronized(resolvedCache) {
                        resolvedCache[cacheKey] = ResolvedCacheEntry(
                            resolved = resolved,
                            streams = fetched,
                            cachedAtMs = System.currentTimeMillis()
                        )
                        while (resolvedCache.size > 64) {
                            val eldest = resolvedCache.keys.firstOrNull() ?: break
                            resolvedCache.remove(eldest)
                        }
                    }

                    val mapped = mapStreams(fetched, resolved.mediaType)
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.READY,
                        badgeText = "Ready",
                        statusDetail = "${mapped.size} fuentes listas para ${hit.title}",
                        sources = mapped,
                        selectedSourceId = mapped.first().id,
                        isPlayEnabled = true
                    )
                }
            }.onFailure { error ->
                _uiState.value = StreamUiState(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "Error",
                    statusDetail = error.message ?: "Error al consultar el addon.",
                    isPlayEnabled = false
                )
            }
        }
    }

    private fun mapStreams(fetched: List<AddonStream>, mediaType: String): List<StreamSourceItem> {
        return fetched.mapIndexed { index, item ->
            StreamSourceItem(
                id = item.id.ifBlank { "stream-$index" },
                sourceName = "Addon Único",
                releaseTitle = item.title,
                quality = item.quality,
                sizeLabel = "Stream",
                audioLabel = mediaType.uppercase(),
                streamUrl = item.url
            )
        }
    }
}
