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
    }

    private var uiState = StreamUiState()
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
            uiState = uiState.copy(isPlayEnabled = false)
            return
        }

        val segments = dataUri?.pathSegments.orEmpty()
        if (segments.size < 3 || segments[0] != "detail") {
            Log.w(TAG, "Formato stremio:// inválido: $dataUri")
            uiState = uiState.copy(isPlayEnabled = false)
            return
        }

        val mediaType = segments[1]
        val streamId = segments.getOrElse(3) { segments[2] }
        val displayTitle = incoming?.getStringExtra(Intent.EXTRA_TITLE)
            ?.takeIf { it.isNotBlank() }
            ?: streamId

        Log.d(TAG, "Entrada STREMIO_URI -> type=$mediaType id=$streamId title=$displayTitle")
        fetchStreamsFromAddon(mediaType, streamId, displayTitle)
    }

    private fun fetchStreamsFromAddon(
        mediaType: String,
        streamId: String,
        displayTitle: String
    ) {
        uiState = StreamUiState(
        badgeType = StatusBadgeType.LOADING,
        badgeText = "Cargando",
        statusDetail = "Consultando addon para $currentTitle...",
        isPlayEnabled = false
    )
        fetchJob = lifecycleScope.launch {
    try {
        // Conecta aquí tu resolver real (ej. SingleAddonResolver) según su firma actual
    } catch (e: Exception) {
        Log.e(TAG, "Error consultando addon: ${e.message}", e)
        uiState = uiState.copy(
            badgeType = StatusBadgeType.ERROR,
            badgeText = "Error",
            statusDetail = e.message ?: "Fallo al consultar el addon.",
            isPlayEnabled = false
        )
    }
}

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            finish()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
}
