package com.streamnext.tv.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.listen
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    companion object {
        private const val TAG = "StreamNextPlayer"
        const val EXTRA_STREAM_URL = "com.streamnext.tv.EXTRA_STREAM_URL"
        const val EXTRA_STREAM_TITLE = "com.streamnext.tv.EXTRA_STREAM_TITLE"
    }

    private var player: ExoPlayer? = null
    private var currentUrl: String = ""
    private var playerView: PlayerView? = null
    private lateinit var controlsOverlay: LinearLayout

    private val resizeModes = intArrayOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_FILL,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    )
    private val resizeNames = arrayOf("Ajustar", "Estirar", "Zoom")
    private var resizeIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val streamUrl = intent.getStringExtra(EXTRA_STREAM_URL).orEmpty().trim()
        if (streamUrl.isBlank()) {
            Log.w(TAG, "EXTRA_STREAM_URL vacío; cerrando PlayerActivity")
            finish()
            return
        }

        // 1. Contenedor principal
        val rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        // 2. Reproductor
        val view = PlayerView(this).apply {
            keepScreenOn = true
            useController = true
            setShowSubtitleButton(true)
            setShowSettingsButton(true)
        }
        this.playerView = view
        rootLayout.addView(view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // 3. Botones flotantes arriba a la derecha (Zoom y Pistas)
        controlsOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(32, 32, 32, 32)
            visibility = View.GONE // Se muestran junto con los controles del reproductor
        }

        val btnResize = createOverlayButton("Pantalla: Ajustar") { button ->
            cycleResizeMode(button)
        }

        val btnTracks = createOverlayButton("Audio / Subs") {
            showTrackSelectorDialog()
        }

        controlsOverlay.addView(btnResize)
        controlsOverlay.addView(btnTracks)

        val overlayParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
        }
        rootLayout.addView(controlsOverlay, overlayParams)

        // Sincronizar visibilidad de nuestros botones con la barra de controles de ExoPlayer
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            controlsOverlay.visibility = visibility
            if (visibility == View.VISIBLE) {
                btnResize.requestFocus() // Enfocar el botón automáticamente en TV
            }
        })

        setContentView(rootLayout)

        val exoPlayer = createPlayer(view)
        player = exoPlayer
        observePlayerEvents(exoPlayer)
        loadMedia(streamUrl, forceReload = true)
    }

    private fun createOverlayButton(text: String, onClick: (Button) -> Unit): Button {
        return Button(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#99000000")) // Fondo negro semitransparente
            isFocusable = true
            isFocusableInTouchMode = false
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = 16
            }
            layoutParams = params
            setOnClickListener { onClick(this) }
        }
    }

    private fun cycleResizeMode(button: Button? = null) {
        resizeIndex = (resizeIndex + 1) % resizeModes.size
        playerView?.resizeMode = resizeModes[resizeIndex]
        val label = "Pantalla: ${resizeNames[resizeIndex]}"
        button?.text = label
        Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
    }

    // Diálogo nativo compatible con TV para elegir Pistas de Audio y Subtítulos
    private fun showTrackSelectorDialog() {
        val exo = player ?: return
        val tracks = exo.currentTracks
        val trackNames = mutableListOf<String>()
        val trackActions = mutableListOf<() -> Unit>()

        // Opción para desactivar subtítulos
        trackNames.add("Subtítulos: Desactivados")
        trackActions.add {
            exo.trackSelectionParameters = exo.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        }

        // Recorrer pistas disponibles (Audio y Texto/Subtítulos)
        for (group in tracks.groups) {
            val type = group.type
            if (type == C.TRACK_TYPE_AUDIO || type == C.TRACK_TYPE_TEXT) {
                val typeLabel = if (type == C.TRACK_TYPE_AUDIO) "Audio" else "Subtítulos"
                for (i in 0 until group.length) {
                    val format = group.getTrackFormat(i)
                    val lang = format.language ?: "Desconocido"
                    val label = format.label ?: "Pista ${i + 1}"
                    val selectedMark = if (group.isTrackSelected(i)) " ✓" else ""

                    trackNames.add("$typeLabel: $label ($lang)$selectedMark")
                    trackActions.add {
                        exo.trackSelectionParameters = exo.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(type, false)
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                            .build()
                    }
                }
            }
        }

        if (trackNames.size <= 1) {
            Toast.makeText(this, "Este video no tiene pistas adicionales", Toast.LENGTH_SHORT).show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("Seleccionar Audio / Subtítulos")
            .setItems(trackNames.toTypedArray()) { _, which ->
                trackActions[which].invoke()
            }
            .show()
    }

    private fun observePlayerEvents(exoPlayer: ExoPlayer) {
        lifecycleScope.launch {
            exoPlayer.listen { events ->
                if (events.contains(Player.EVENT_PLAYER_ERROR)) {
                    val error = exoPlayer.playerError
                    Log.e(TAG, "Error (${error?.errorCodeName}): ${error?.message}", error)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val nextUrl = intent.getStringExtra(EXTRA_STREAM_URL).orEmpty().trim()
        if (nextUrl.isNotBlank()) {
            loadMedia(nextUrl, forceReload = false)
        }
    }

    private fun createPlayer(playerView: PlayerView): ExoPlayer {
        val renderersFactory = DefaultRenderersFactory(this).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        }
        val trackSelector = DefaultTrackSelector(this).apply {
            setParameters(buildUponParameters().setIgnoredTextSelectionFlags(0))
        }
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        return ExoPlayer.Builder(this, renderersFactory)
            .setTrackSelector(trackSelector)
            .build()
            .also { exo ->
                exo.setAudioAttributes(audioAttributes, true)
                playerView.player = exo
            }
    }

    private fun loadMedia(url: String, forceReload: Boolean) {
        val exo = player ?: return
        if (!forceReload && url == currentUrl && exo.playbackState != Player.STATE_IDLE) {
            exo.playWhenReady = true
            return
        }
        currentUrl = url
        exo.setMediaItem(MediaItem.fromUri(url))
        exo.prepare()
        exo.playWhenReady = true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val exo = player
        if (exo != null && playerView?.isControllerFullyVisible == false) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (exo.isPlaying) exo.pause() else exo.play()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    val target = (exo.currentPosition + 10_000L).coerceAtMost(
                        exo.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                        )
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    exo.seekTo((exo.currentPosition - 10_000L).coerceAtLeast(0L))
                    return true
                   }
               }
          }
              return super.onKeyDown(keyCode, event)
       }
override fun onStop() {
super.onStop()
player?.pause()
}
override fun onDestroy() {
releasePlayer()
super.onDestroy()
}
private fun releasePlayer() {
player?.release()
player = null
playerView?.player = null
currentUrl = ""
}
}
