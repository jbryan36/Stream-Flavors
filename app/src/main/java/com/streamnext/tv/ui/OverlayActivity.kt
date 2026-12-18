package com.streamnext.tv.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnext.tv.R
import com.streamnext.tv.data.AddonStream
import com.streamnext.tv.data.ResolvedTitle
import com.streamnext.tv.data.SingleAddonResolver
import com.streamnext.tv.data.WatchNextConfigReader
import com.streamnext.tv.player.PlayerActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class OverlayActivity : FragmentActivity() {

    private val tempTmdbKey = ""
    private val tempAddonUrl = "https://addon-unico-ejemplo.local"

    private val resolver by lazy {
        val config = WatchNextConfigReader.readConfig(
            context = this,
            fallbackTmdbKey = tempTmdbKey,
            fallbackAddonUrl = tempAddonUrl
        )
        SingleAddonResolver(
            addonBaseUrl = config.addonUrl,
            tmdbKey = config.tmdbKey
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
            val titleInput = resolveTitleWithCompanionFlow(intent)
            if (titleInput.isNullOrBlank()) {
                _uiState.value = StreamUiState(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "Error",
                    statusDetail = "Sin título en el Intent ni en Next Companion.",
                    isPlayEnabled = false
                )
                return@launch
            }
            resolveAndLoadStreams(titleInput)
        }


    private fun resolveTitleFromIntentOrCompanion(intent: Intent?): String {
        val fromExtras = intent?.let { extractTitleFromExtras(it) }.orEmpty()
        if (fromExtras.isNotBlank()) return fromExtras

        val dataStr = intent?.dataString.orEmpty()
        val isOpaqueUrl = dataStr.contains("watch.amazon.", ignoreCase = true) ||
            dataStr.contains("netflix.com/", ignoreCase = true)

        if (isOpaqueUrl || dataStr.isBlank()) {
            val hit = queryCompanionLatest()
            if (hit != null) return hit.title
        }

        // Si no es URL opaca (ej. prueba manual con ID TMDb "27205"), se respeta; si no, vacío
        return if (!isOpaqueUrl && dataStr.isNotBlank()) dataStr.trim() else ""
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

                val titleIdx = cursor.getColumnIndex("title")
                val hintIdx = cursor.getColumnIndex("hint_type")
                val yearIdx = cursor.getColumnIndex("year")
                val seenIdx = cursor.getColumnIndex("last_seen_at")

                val title = if (titleIdx >= 0) cursor.getString(titleIdx)?.trim().orEmpty() else ""
                if (title.length < 2) return null

                val lastSeenAt = if (seenIdx >= 0) cursor.getLong(seenIdx) else 0L
                val now = System.currentTimeMillis()
                if (lastSeenAt <= 0L || (now - lastSeenAt) > COMPANION_MAX_AGE_MS) return null

                CompanionHit(
                    title = title,
                    hintType = if (hintIdx >= 0) cursor.getString(hintIdx) else null,
                    year = if (yearIdx >= 0) cursor.getString(yearIdx) else null,
                    lastSeenAt = lastSeenAt
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun resolveTitleWithCompanionFlow(intent: Intent?): String? {
        val fromExtras = intent?.let { extractTitleFromExtras(it) }.orEmpty()
        if (fromExtras.isNotBlank()) return fromExtras

        val dataStr = intent?.dataString.orEmpty()
        val isOpaqueUrl = dataStr.contains("watch.amazon.", ignoreCase = true) ||
            dataStr.contains("netflix.com/", ignoreCase = true)

        // Si no es URL opaca y trae ID/texto directo, úsalo sin esperar a Companion
        if (!isOpaqueUrl && dataStr.isNotBlank()) return dataStr.trim()

        _uiState.value = StreamUiState(
            badgeType = StatusBadgeType.LOADING,
            badgeText = "Cargando",
            statusDetail = "Esperando companeon",
            isPlayEnabled = false
        )

        // Reintentos cortos (lee el ContentProvider cuando asienta la ventana)
        val delaysMs = listOf(0L, 300L, 600L)
        for (delay in delaysMs) {
            if (delay > 0L) kotlinx.coroutines.delay(delay)
            val hit = queryCompanionLatest()
            if (hit != null && hit.title.isNotBlank()) {
                _uiState.value = _uiState.value.copy(
                    badgeType = StatusBadgeType.LOADING,
                    badgeText = "Cargando",
                    statusDetail = "Título encontrado: ${hit.title}"
                )
                return hit.title
            }
        }
        return null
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

    private fun resolveAndLoadStreams(titleInput: String) {
        val cacheKey = titleInput.trim().lowercase()
        val now = System.currentTimeMillis()

        // 1. Cache-first: si ya está resuelto y vigente, omite el estado de carga
        val cached = synchronized(resolvedCache) { resolvedCache[cacheKey] }
        if (cached != null && (now - cached.cachedAtMs) <= STREAM_CACHE_TTL_MS && cached.streams.isNotEmpty()) {
            val mapped = mapStreams(cached.streams, cached.resolved.mediaType)
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.READY,
                badgeText = "Ready",
                statusDetail = "${mapped.size} fuentes listas (caché) · ${cached.resolved.title.ifBlank { cached.resolved.tmdbId }}",
                sources = mapped,
                selectedSourceId = mapped.first().id,
                isPlayEnabled = true
            )
            return
        }

        // 2. Título nuevo o vencido: muestra estado de carga y resuelve
        lifecycleScope.launch {
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.LOADING,
                badgeText = "Cargando",
                statusDetail = "Resolviendo título con TMDb...",
                isPlayEnabled = false
            )

            val resolvedResult = resolver.resolveFromTitleOrId(titleInput)
            if (resolvedResult.isFailure) {
                val err = resolvedResult.exceptionOrNull()
                _uiState.value = StreamUiState(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "Error",
                    statusDetail = err?.message ?: "No se pudo resolver el contenido.",
                    isPlayEnabled = false
                )
                return@launch
            }

            val resolved: ResolvedTitle = resolvedResult.getOrNull() ?: return@launch

            _uiState.value = _uiState.value.copy(
                statusDetail = "Consultando addon para ${resolved.tmdbId} (${resolved.mediaType})..."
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
                        statusDetail = "El addon no devolvió streams para ${resolved.tmdbId}.",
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
                        statusDetail = "${mapped.size} fuentes listas para ${resolved.title.ifBlank { resolved.tmdbId }}",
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
