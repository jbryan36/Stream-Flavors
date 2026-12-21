package com.streamnext.tv.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    companion object {
        private const val TAG = "StreamNextPlayer"
        const val EXTRA_STREAM_URL = "com.streamnext.tv.EXTRA_STREAM_URL"
        const val EXTRA_STREAM_TITLE = "com.streamnext.tv.EXTRA_STREAM_TITLE"
    }

    private var player: ExoPlayer? = null
    private var trackSelector: DefaultTrackSelector? = null
    private var currentUrl: String = ""
    private var playerView: PlayerView? = null
    private lateinit var controlsOverlay: LinearLayout
    private lateinit var btnResize: Button
    private lateinit var btnTracks: Button

    private val resizeModes = intArrayOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_FILL,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    )
    private val resizeNames = arrayOf("Ajustar", "Estirar", "Zoom")
    private var resizeIndex = 0

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Error (${error.errorCodeName}): ${error.message}", error)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val streamUrl = intent.getStringExtra(EXTRA_STREAM_URL).orEmpty().trim()
        if (streamUrl.isBlank()) {
            Log.w(TAG, "EXTRA_STREAM_URL vacío; cerrando PlayerActivity")
            finish()
            return
        }

        val rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        val view = PlayerView(this).apply {
            keepScreenOn = true
            useController = true
            setShowSubtitleButton(true)
            controllerShowTimeoutMs = 4500
        }
        this.playerView = view
        rootLayout.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        controlsOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(32, 32, 32, 32)
            visibility = View.GONE
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
       }


        btnResize = createOverlayButton("Pantalla: Ajustar") { button ->
            cycleResizeMode(button)
        }

        btnTracks = createOverlayButton("Audio / Subs") {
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

        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            controlsOverlay.visibility = visibility
            if (visibility == View.VISIBLE) {
                applyTvButtonStyle(btnResize, selected = resizeIndex != 0)
                applyTvButtonStyle(btnTracks, selected = false)
            }
        })

        setContentView(rootLayout)

        val exoPlayer = createPlayer(view)
        player = exoPlayer
        loadMedia(streamUrl, forceReload = true)
    }

    private fun createOverlayButton(text: String, onClick: (Button) -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = 14f
            setPadding(24, 14, 24, 14)
            isFocusable = true
            isFocusableInTouchMode = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = 16
            }
            applyTvButtonStyle(this, selected = false)
            setOnFocusChangeListener { v, _ ->
                val btn = v as Button
                val isResize = btn == btnResize
                applyTvButtonStyle(btn, selected = isResize && resizeIndex != 0)
                btn.animate().scaleX(if (btn.isFocused) 1.06f else 1.0f)
                    .scaleY(if (btn.isFocused) 1.06f else 1.0f)
                    .setDuration(120)
                    .start()
            }
            setOnClickListener { onClick(this) }
        }
    }

    private fun applyTvButtonStyle(button: Button, selected: Boolean) {
        val bg = GradientDrawable().apply {
            cornerRadius = 14f
            setColor(
                when {
                    button.isFocused -> Color.parseColor("#F2FFFFFF")
                    selected -> Color.parseColor("#CC1D4ED8")
                    else -> Color.parseColor("#A6111827")
                }
            )
            setStroke(
                if (button.isFocused) 4 else 2,
                if (button.isFocused) Color.WHITE else Color.parseColor("#66FFFFFF")
            )
        }
        button.background = bg
        button.setTextColor(if (button.isFocused) Color.BLACK else Color.WHITE)
    }

    private fun cycleResizeMode(button: Button? = null) {
        val view = playerView ?: return
        resizeIndex = (resizeIndex + 1) % resizeModes.size
        val mode = resizeModes[resizeIndex]

        view.resizeMode = mode
        when (mode) {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> {
                view.scaleX = 1.18f
                view.scaleY = 1.18f
            }
            else -> {
                view.scaleX = 1.0f
                view.scaleY = 1.0f
            }
        }
        view.requestLayout()
        view.invalidate()

        val label = "Pantalla: ${resizeNames[resizeIndex]}"
        button?.text = label
        applyTvButtonStyle(btnResize, selected = resizeIndex != 0)
        Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
    }

    private fun showTrackSelectorDialog() {
        val exo = player ?: return
        val tracks = exo.currentTracks
        val trackNames = mutableListOf<String>()
        val trackActions = mutableListOf<() -> Unit>()

        trackNames.add("Subtítulos: Desactivados")
        trackActions.add {
            exo.trackSelectionParameters = exo.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            Toast.makeText(this, "Subtítulos desactivados", Toast.LENGTH_SHORT).show()
        }

        for (group in tracks.groups) {
            val type = group.type
            if (type == C.TRACK_TYPE_AUDIO || type == C.TRACK_TYPE_TEXT) {
                val typeLabel = if (type == C.TRACK_TYPE_AUDIO) "Audio" else "Subtítulos"
                for (i in 0 until group.length) {
                    val format = group.getTrackFormat(i)
                    val lang = format.language ?: "und"
                    val label = format.label ?: "Pista ${i + 1}"
                    val selectedMark = if (group.isTrackSelected(i)) " ✓" else ""

                    trackNames.add("$typeLabel: $label ($lang)$selectedMark")
                    trackActions.add {
                        exo.trackSelectionParameters = exo.trackSelectionParameters
                            .buildUpon()
                            .clearOverridesOfType(type)
                            .setTrackTypeDisabled(type, false)
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                            .build()
                        val badgeLang = if (type == C.TRACK_TYPE_AUDIO) lang else null
                        if (badgeLang != null) {
                            btnTracks.text = "Audio: $badgeLang"
                        }
                        Toast.makeText(this, "Aplicando $typeLabel: $label", Toast.LENGTH_SHORT).show()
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
        val selector = DefaultTrackSelector(this).apply {
            setParameters(
                buildUponParameters()
                    .setIgnoredTextSelectionFlags(0)
                    .setSelectUndeterminedTextLanguage(true)
            )
        }
        trackSelector = selector

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        return ExoPlayer.Builder(this, renderersFactory)
            .setTrackSelector(selector)
            .setSeekBackIncrementMs(5_000L)
            .setSeekForwardIncrementMs(15_000L)
            .build()
            .also { exo ->
                exo.setAudioAttributes(audioAttributes, true)
                exo.addListener(playerListener)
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
        btnTracks.text = "Audio / Subs"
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
                    exo.seekTo(target)
                    return true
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
        player?.removeListener(playerListener)
        player?.release()
        player = null
        trackSelector = null
        playerView?.player = null
        currentUrl = ""
    }
}
