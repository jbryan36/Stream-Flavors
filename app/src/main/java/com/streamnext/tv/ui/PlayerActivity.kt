package com.streamnext.tv.ui

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class OverlayActivity : ComponentActivity() {

    companion object {
        private const val TAG = "StreamNextAddon"
        const val EXTRA_STREAM_URL = "com.streamnext.tv.EXTRA_STREAM_URL"
        const val EXTRA_STREAM_TITLE = "com.streamnext.tv.EXTRA_STREAM_TITLE"
    }

    private var uiState = StreamUiState()
    private var currentTitle: String = ""
    private var fetchJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        if (!dataUri?.scheme.equals("stremio", ignoreCase = true)) {
            Log.w(TAG, "Intent ignorado: se esperaba stremio:// y llegó data=$dataUri")
            uiState = StreamUiState(
                badgeType = StatusBadgeType.ERROR,
                badgeText = "En espera",
                statusDetail = "Esperando enlace stremio:// desde Companion.",
                isPlayEnabled = false
            )
            return
        }

        val segments = dataUri?.pathSegments.orEmpty()
        if (segments.size < 3 || segments[0] != "detail") {
            Log.w(TAG, "Formato stremio:// inválido: $dataUri")
            uiState = StreamUiState(
                badgeType = StatusBadgeType.ERROR,
                badgeText = "URI inválida",
                statusDetail = "Formato no soportado: $dataUri",
                isPlayEnabled = false
            )
            return
        }

        val mediaType = segments[1]
        val streamId = segments.getOrElse(3) { segments[2] }
        currentTitle = incoming?.getStringExtra(Intent.EXTRA_TITLE)
            ?.takeIf { it.isNotBlank() }
            ?: streamId

        Log.d(TAG, "Entrada STREMIO_URI -> type=$mediaType id=$streamId title=$currentTitle")
        fetchStreamsFromAddon(mediaType, streamId)
    }

    private fun fetchStreamsFromAddon(mediaType: String, streamId: String) {
        uiState = StreamUiState(
            badgeType = StatusBadgeType.LOADING,
            badgeText = "Cargando",
            statusDetail = "Consultando addon para $currentTitle...",
            isPlayEnabled = false
        )

        fetchJob = lifecycleScope.launch {
            try {
                // Conecta aquí tu resolver actual (ej. tu clase de addon existente)
                // y mapea el resultado a List<StreamSourceItem>.
                val sources: List<StreamSourceItem> = emptyList()

                if (sources.isEmpty()) {
                    uiState = StreamUiState(
                        badgeType = StatusBadgeType.ERROR,
                        badgeText = "Sin fuentes",
                        statusDetail = "No se encontraron streams para $currentTitle.",
                        sources = emptyList(),
                        selectedSourceId = null,
                        isPlayEnabled = false
                    )
                } else {
                    uiState = StreamUiState(
                        badgeType = StatusBadgeType.READY,
                        badgeText = "Ready",
                        statusDetail = "${sources.size} fuente(s) disponible(s)",
                        sources = sources,
                        selectedSourceId = sources.first().id,
                        isPlayEnabled = true
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error consultando addon: ${e.message}", e)
                uiState = StreamUiState(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "Error",
                    statusDetail = e.message ?: "Fallo al consultar el addon.",
                    isPlayEnabled = false
                )
            }
        }
    }

    private fun selectSource(sourceId: String) {
        if (uiState.sources.any { it.id == sourceId }) {
            uiState = uiState.copy(selectedSourceId = sourceId, isPlayEnabled = true)
        }
    }

    private fun launchSelectedSource() {
        val chosen = uiState.sources.firstOrNull { it.id == uiState.selectedSourceId }
            ?: uiState.sources.firstOrNull()
            ?: return

        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(EXTRA_STREAM_URL, chosen.streamUrl)
            putExtra(EXTRA_STREAM_TITLE, chosen.releaseTitle.ifBlank { currentTitle })
        }
        startActivity(intent)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            finish()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
