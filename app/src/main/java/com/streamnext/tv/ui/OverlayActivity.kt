package com.streamnext.tv.ui

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

enum class StatusBadgeType {
    LOADING,
    READY,
    ERROR
}

data class StreamOption(
    val title: String,
    val subtitle: String,
    val streamUrl: String,
    val headers: Map<String, String> = emptyMap()
)

data class StreamUiState(
    val mediaTitle: String = "",
    val badgeType: StatusBadgeType = StatusBadgeType.LOADING,
    val badgeText: String = "Esperando",
    val statusDetail: String = "",
    val streams: List<StreamOption> = emptyList(),
    val selectedIndex: Int = 0,
    val isPlayEnabled: Boolean = false
)

class OverlayActivity : ComponentActivity() {

    companion object {
        private const val TAG = "StreamNextAddon"
    }

    private val _uiState = mutableStateOf(StreamUiState())
    val uiState: State<StreamUiState> = _uiState

    private var fetchJob: Job? = null
    // Reemplaza por tu instancia real de SingleAddonResolver (Umbra en beta cerrada)
    private val addonResolver by lazy { SingleAddonResolver(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            // Conecta aquí tu Composable de barra lateral pasándole _uiState.value
            // OverlaySidebar(
            //     state = _uiState.value,
            //     onSelectStream = { index -> selectStream(index) },
            //     onPlayClick = { launchSelectedStream() },
            //     onDismiss = { finish() }
            // )
        }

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
        val isStremioUri = dataUri?.scheme.equals("stremio", ignoreCase = true)

        if (!isStremioUri) {
            Log.w(TAG, "Intent ignorado: se esperaba stremio:// y llegó data=$dataUri")
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.ERROR,
                badgeText = "En espera",
                statusDetail = "Esperando enlace stremio:// desde Companion.",
                isPlayEnabled = false
            )
            return
        }

        // Formato esperado: stremio:///detail/{type}/{metaId}/{videoId}
        val segments = dataUri?.pathSegments.orEmpty()
        if (segments.size < 3 || segments[0] != "detail") {
            Log.w(TAG, "Formato stremio:// inválido: $dataUri")
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.ERROR,
                badgeText = "URI inválida",
                statusDetail = "Formato no soportado: $dataUri",
                isPlayEnabled = false
            )
            return
        }

        val mediaType = segments[1] // "movie" o "series"
        val streamId = segments.getOrElse(3) { segments[2] } // ej. "tt0903747:1:1"
        val displayTitle = incoming?.getStringExtra(Intent.EXTRA_TITLE)
            ?.takeIf { it.isNotBlank() }
            ?: streamId

        Log.d(TAG, "Entrada STREMIO_URI -> type=$mediaType id=$streamId title=$displayTitle")
        fetchStreamsFromAddon(mediaType = mediaType, streamId = streamId, displayTitle = displayTitle)
    }

    private fun fetchStreamsFromAddon(
        mediaType: String,
        streamId: String,
        displayTitle: String
    ) {
        _uiState.value = StreamUiState(
            mediaTitle = displayTitle,
            badgeType = StatusBadgeType.LOADING,
            badgeText = "Cargando",
            statusDetail = "Consultando addon...",
            isPlayEnabled = false
        )

        fetchJob = lifecycleScope.launch {
            try {
                // Ajusta la llamada a la firma exacta de tu SingleAddonResolver
                val results: List<StreamOption> = addonResolver.fetchStreams(mediaType, streamId)

                if (results.isEmpty()) {
                    _uiState.value = _uiState.value.copy(
                        badgeType = StatusBadgeType.ERROR,
                        badgeText = "Sin fuentes",
                        statusDetail = "El addon no devolvió enlaces para $displayTitle.",
                        streams = emptyList(),
                        isPlayEnabled = false
                    )
                } else {
                    Log.d(TAG, "Addon OK -> ${results.size} streams para $streamId")
                    _uiState.value = _uiState.value.copy(
                        badgeType = StatusBadgeType.READY,
                        badgeText = "Ready",
                        statusDetail = "${results.size} fuente(s) disponible(s)",
                        streams = results,
                        selectedIndex = 0,
                        isPlayEnabled = true
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error consultando addon: ${e.message}", e)
                _uiState.value = _uiState.value.copy(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "Error",
                    statusDetail = e.message ?: "Fallo de red al consultar addon.",
                    isPlayEnabled = false
                )
            }
        }
    }

    private fun selectStream(index: Int) {
        val list = _uiState.value.streams
        if (index in list.indices) {
            _uiState.value = _uiState.value.copy(selectedIndex = index)
        }
    }

    private fun launchSelectedStream() {
        val state = _uiState.value
        val chosen = state.streams.getOrNull(state.selectedIndex) ?: return

        Log.d(TAG, "Abriendo PlayerActivity -> url=${chosen.streamUrl}")
        val playerIntent = Intent(this, PlayerActivity::class.java).apply {
            putExtra("EXTRA_STREAM_URL", chosen.streamUrl)
            putExtra("EXTRA_TITLE", state.mediaTitle)
            if (chosen.headers.isNotEmpty()) {
                putExtra("EXTRA_HEADERS", HashMap(chosen.headers))
            }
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
