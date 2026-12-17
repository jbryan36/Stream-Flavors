package com.streamnext.tv.ui

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnext.tv.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class OverlayActivity : FragmentActivity() {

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
                statusSubtitle = "Seleccionado: ${selectedItem.quality} · ${selectedItem.sourceName}"
            )
        }

        sourcesRecyclerView.layoutManager = LinearLayoutManager(this)
        sourcesRecyclerView.adapter = sourceAdapter

        playButton.setOnClickListener {
            val current = _uiState.value
            val chosen = current.sources.firstOrNull { it.id == current.selectedSourceId }
                ?: current.sources.firstOrNull()

            if (current.isPlayEnabled && chosen != null) {
                Toast.makeText(
                    this,
                    "Listo para Media3: ${chosen.releaseTitle}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        observeState()
        loadMockSidebarPreview()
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

    private fun loadMockSidebarPreview() {
        lifecycleScope.launch {
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.LOADING,
                badgeText = "Cargando",
                statusDetail = "Buscando fuentes en el addon único...",
                isPlayEnabled = false
            )

            delay(800)

            val previewSources = listOf(
                StreamSourceItem(
                    id = "src-1",
                    sourceName = "Addon Único",
                    releaseTitle = "Dune.Part.Two.2024.2160p.WEB-DL.DDP5.1",
                    quality = "4K HDR",
                    sizeLabel = "14.2 GB",
                    audioLabel = "Latino / Dual",
                    streamUrl = "https://example.com/dune-4k.mp4"
                ),
                StreamSourceItem(
                    id = "src-2",
                    sourceName = "Addon Único",
                    releaseTitle = "Dune.Part.Two.2024.1080p.BluRay.x264",
                    quality = "1080p",
                    sizeLabel = "4.1 GB",
                    audioLabel = "Castellano",
                    streamUrl = "https://example.com/dune-1080p.mp4"
                )
            )

            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.READY,
                badgeText = "Ready",
                statusDetail = "2 fuentes listas · Pulsa PLAY para iniciar",
                sources = previewSources,
                selectedSourceId = previewSources.first().id,
                isPlayEnabled = true
            )
        }
    }
}
