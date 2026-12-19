package com.streamnext.tv.ui

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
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
//import com.streamnext.tv.player.PlayerActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class OverlayActivity : FragmentActivity() {

    companion object {
        private const val TAG = "StreamNextAddon"
    }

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

    private var currentTitle: String = ""
    private var fetchJob: Job? = null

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

        playButton.setOnClickListener { launchSelectedSource() }

        observeState()
        routeIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        routeIncomingIntent(intent)
    }

    private fun routeIncomingIntent(incoming: Intent?) {
        fetchJob?.cancel()

        val dataUri = incoming?.data
        if (dataUri == null || !dataUri.scheme.equals("stremio", ignoreCase = true)) {
            Log.w(TAG, "Intent ignorado: se esperaba stremio:// y llegó data=$dataUri")
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.ERROR,
                badgeText = "En espera",
                statusDetail = "Esperando enlace stremio:// desde Companion.",
                isPlayEnabled = false
            )
            return
        }

        val segments = dataUri.pathSegments.orEmpty()
        val mediaType = segments.getOrNull(1)?.lowercase().orEmpty()
        val rawId = segments.getOrNull(3) ?: segments.getOrNull(2).orEmpty()
        val imdbBase = rawId.substringBefore(":").trim()

        if (segments.firstOrNull() != "detail" || !imdbBase.startsWith("tt", ignoreCase = true)) {
            Log.w(TAG, "URI stremio:// inválida: $dataUri")
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.ERROR,
                badgeText = "URI inválida",
                statusDetail = "Formato no soportado: $dataUri",
                isPlayEnabled = false
            )
            return
        }

        val streamId = if (mediaType == "series" && !rawId.contains(":")) {
            "$imdbBase:1:1"
        } else {
            rawId
        }

        currentTitle = incoming?.getStringExtra(Intent.EXTRA_TITLE)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: imdbBase

        Log.d(TAG, "Entrada STREMIO_URI -> type=$mediaType id=$streamId title=$currentTitle")
        fetchStreamsFromAddon(mediaType = mediaType, streamId = streamId, imdbId = imdbBase)
    }

    private fun fetchStreamsFromAddon(mediaType: String, streamId: String, imdbId: String) {
        _uiState.value = StreamUiState(
            badgeType = StatusBadgeType.LOADING,
            badgeText = "Cargando",
            statusDetail = "Consultando addon para $currentTitle...",
            isPlayEnabled = false
        )

        fetchJob = lifecycleScope.launch {
            val result = resolver.fetchStreams(
                tmdbId = "",
                mediaType = mediaType,
                imdbId = streamId.ifBlank { imdbId }
            )

            result.onSuccess { fetched ->
                if (fetched.isEmpty()) {
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.ERROR,
                        badgeText = "Sin fuentes",
                        statusDetail = "El addon no devolvió streams para $currentTitle.",
                        isPlayEnabled = false
                    )
                } else {
                    val mapped = mapStreams(fetched, mediaType)
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.READY,
                        badgeText = "Ready",
                        statusDetail = "${mapped.size} fuente(s) para $currentTitle",
                        sources = mapped,
                        selectedSourceId = mapped.first().id,
                        isPlayEnabled = true
                    )
                }
            }.onFailure { error ->
                Log.e(TAG, "Error consultando addon: ${error.message}", error)
                _uiState.value = StreamUiState(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "Error",
                    statusDetail = error.message ?: "Fallo al consultar el addon.",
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

    private fun launchSelectedSource() {
        val current = _uiState.value
        val chosen = current.sources.firstOrNull { it.id == current.selectedSourceId }
            ?: current.sources.firstOrNull()
            ?: return

        if (!current.isPlayEnabled) return

        val playerIntent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_STREAM_URL, chosen.streamUrl)
            putExtra(PlayerActivity.EXTRA_STREAM_TITLE, chosen.releaseTitle.ifBlank { currentTitle })
        }
        startActivity(playerIntent)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            finish()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
