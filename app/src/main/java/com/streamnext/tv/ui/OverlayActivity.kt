package com.streamnext.tv.ui

import android.content.Intent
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
import com.streamnext.tv.data.SingleAddonResolver
import com.streamnext.tv.data.WatchNextConfigReader
import com.streamnext.tv.player.PlayerActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class OverlayActivity : FragmentActivity() {

    // Configuración temporal aislada (luego vendrá del ContentProvider de YT-WatchNext)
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

        val actionStr = intent?.action ?: "sin-action"
        val dataStr = intent?.dataString.orEmpty()
        val extrasStr = intent?.extras?.keySet()
        ?.joinToString(", ") { key -> "$key=${intent?.extras?.get(key)}" }
        .orEmpty()

        observeState()

        // Si abres la Activity sin Intent real en pruebas, usa un ID de TMDb de prueba (ej. "27205")
        val rawInput = intent?.dataString.orEmpty().ifBlank { "27205" }
        resolveAndLoadStreams(rawInput)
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

        private fun resolveAndLoadStreams(rawInput: String) {
        lifecycleScope.launch {
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.LOADING,
                badgeText = "Cargando",
                statusDetail = "Resolviendo título / ID con TMDb...",
                isPlayEnabled = false
            )

            val resolvedResult: Result<ResolvedTitle> = resolver.resolveFromTitleOrId(rawInput)
            resolvedResult.onFailure { error: Throwable ->
                _uiState.value = StreamUiState(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "Error",
                    statusDetail = error.message ?: "No se pudo resolver el contenido en TMDb.",
                    isPlayEnabled = false
                )
                return@launch
            }

            val resolved: ResolvedTitle = resolvedResult.getOrThrow()

            _uiState.value = _uiState.value.copy(
                statusDetail = "Consultando addon para ${resolved.tmdbId} (${resolved.mediaType})..."
            )

            val result: Result<List<AddonStream>> = resolver.fetchStreams(
                tmdbId = resolved.tmdbId,
                mediaType = resolved.mediaType,
                imdbId = resolved.imdbId
            )

            result.onSuccess { fetched: List<AddonStream> ->
                if (fetched.isEmpty()) {
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.ERROR,
                        badgeText = "Error",
                        statusDetail = "El addon no devolvió streams para ${resolved.tmdbId}.",
                        isPlayEnabled = false
                    )
                } else {
                    val mapped: List<StreamSourceItem> = fetched.mapIndexed { index: Int, item: AddonStream ->
                        StreamSourceItem(
                            id = item.id.ifBlank { "stream-$index" },
                            sourceName = "Addon Único",
                            releaseTitle = item.title,
                            quality = item.quality,
                            sizeLabel = "Stream",
                            audioLabel = resolved.mediaType.uppercase(),
                            streamUrl = item.url
                        )
                    }
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.READY,
                        badgeText = "Ready",
                        statusDetail = "${mapped.size} fuentes listas para ${resolved.title.ifBlank { resolved.tmdbId }}",
                        sources = mapped,
                        selectedSourceId = mapped.first().id,
                        isPlayEnabled = true
                    )
                }
            }.onFailure { error: Throwable ->
                _uiState.value = StreamUiState(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "Error",
                    statusDetail = error.message ?: "Error al consultar el addon.",
                    isPlayEnabled = false
                )
            }
        }
    }
}
