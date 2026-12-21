package com.streamnext.tv.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    companion object {
        private const val TAG = "StreamNextPlayer"
        private const val PREFS_PROGRESS = "streamnext_progress"
        private const val MIN_SAVE_POSITION_MS = 15_000L
        private const val COMPLETION_THRESHOLD = 0.92f
        private const val SAVE_INTERVAL_MS = 15_000L

        const val EXTRA_STREAM_URL = "com.streamnext.tv.EXTRA_STREAM_URL"
        const val EXTRA_STREAM_TITLE = "com.streamnext.tv.EXTRA_STREAM_TITLE"
        const val EXTRA_SUBTITLE_URL = "com.streamnext.tv.EXTRA_SUBTITLE_URL"
    }

    private var player: ExoPlayer? = null
    private var trackSelector: DefaultTrackSelector? = null
    private var currentUrl: String = ""
    private var currentMediaKey: String = ""
    private var hasRestoredProgress: Boolean = false
    private var playerView: PlayerView? = null
    private lateinit var controlsOverlay: LinearLayout
    private lateinit var btnSkipIntro: Button
    private lateinit var btnResize: Button
    private lateinit var btnTracks: Button

    private val progressHandler = Handler(Looper.getMainLooper())
    private val saveProgressRunnable = object : Runnable {
        override fun run() {
            savePlaybackProgress()
            if (player?.isPlaying == true) {
                progressHandler.postDelayed(this, SAVE_INTERVAL_MS)
            }
        }
    }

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
            Toast.makeText(
                this@PlayerActivity,
                "Error de reproducción (${error.errorCodeName})",
                Toast.LENGTH_SHORT
            ).show()
        }

        override fun onTracksChanged(tracks: Tracks) {
            updateAudioBadge(tracks)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY && !hasRestoredProgress) {
                hasRestoredProgress = true
                restorePlaybackProgress()
            } else if (playbackState == Player.STATE_ENDED) {
                clearPlaybackProgress()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            progressHandler.removeCallbacks(saveProgressRunnable)
            if (isPlaying) {
                progressHandler.postDelayed(saveProgressRunnable, SAVE_INTERVAL_MS)
            } else {
                savePlaybackProgress()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Permite a Media3 negociar la tasa de refresco óptima (24Hz/60Hz) en Android TV
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = 0
            }
        }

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

            // Estilo de subtítulos limpio para anime y películas (sin caja negra)
            subtitleView?.apply {
                setApplyEmbeddedStyles(false)
                setApplyEmbeddedFontSizes(false)
                setFractionalTextSize(0.055f)
                setStyle(
                    CaptionStyleCompat(
                        Color.WHITE,
                        Color.TRANSPARENT,
                        Color.TRANSPARENT,
                        CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                        Color.BLACK,
                        Typeface.DEFAULT_BOLD
                    )
                )
            }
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

        btnSkipIntro = createOverlayButton("+85s Intro") {
            player?.let { exo ->
                val target = (exo.currentPosition + 85_000L).coerceAtMost(
                    exo.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                )
                exo.seekTo(target)
                savePlaybackProgress()
                Toast.makeText(this, "Intro saltada (+85s)", Toast.LENGTH_SHORT).show()
            }
        }

        btnResize = createOverlayButton("Pantalla: Ajustar") { button ->
            cycleResizeMode(button)
        }

        btnTracks = createOverlayButton("Audio / Subs") {
            showTrackSelectorDialog()
        }

        // IDs explícitos y encadenamiento bidireccional para D-Pad en Android TV
        btnSkipIntro.id = View.generateViewId()
        btnResize.id = View.generateViewId()
        btnTracks.id = View.generateViewId()

        btnSkipIntro.nextFocusLeftId = btnTracks.id
        btnSkipIntro.nextFocusRightId = btnResize.id

        btnResize.nextFocusLeftId = btnSkipIntro.id
        btnResize.nextFocusRightId = btnTracks.id

        btnTracks.nextFocusLeftId = btnResize.id
        btnTracks.nextFocusRightId = btnSkipIntro.id

        controlsOverlay.addView(btnSkipIntro)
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
                applyTvButtonStyle(btnSkipIntro, selected = false)
                applyTvButtonStyle(btnResize, selected = resizeIndex != 0)
                applyTvButtonStyle(btnTracks, selected = false)
            }
        })

        setContentView(rootLayout)

        val exoPlayer = createPlayer(view)
        player = exoPlayer
        loadMedia(intent, forceReload = true)
    }

    private fun buildMediaKey(sourceIntent: Intent): String {
        val title = sourceIntent.getStringExtra(EXTRA_STREAM_TITLE).orEmpty().trim()
        val url = sourceIntent.getStringExtra(EXTRA_STREAM_URL).orEmpty().trim()
        val identifier = if (title.isNotBlank()) {
            title.lowercase(Locale.ROOT)
        } else {
            url.substringBefore("?")
        }
        return "pos_${identifier.hashCode()}"
    }

    private fun savePlaybackProgress() {
        val exo = player ?: return
        val key = currentMediaKey
        if (key.isBlank()) return

        val duration = exo.duration
        val position = exo.currentPosition
        if (duration <= 0L) return

        val prefs = getSharedPreferences(PREFS_PROGRESS, MODE_PRIVATE)
        val ratio = position.toFloat() / duration.toFloat()

        prefs.edit().apply {
            when {
                ratio >= COMPLETION_THRESHOLD -> remove(key)
                position >= MIN_SAVE_POSITION_MS -> putLong(key, position)
            }
            apply()
        }
    }

    private fun clearPlaybackProgress() {
        val key = currentMediaKey
        if (key.isBlank()) return
        getSharedPreferences(PREFS_PROGRESS, MODE_PRIVATE)
            .edit()
            .remove(key)
            .apply()
    }

    private fun restorePlaybackProgress() {
        val exo = player ?: return
        val key = currentMediaKey
        if (key.isBlank()) return

        val prefs = getSharedPreferences(PREFS_PROGRESS, MODE_PRIVATE)
        val savedPos = prefs.getLong(key, 0L)
        val duration = exo.duration

        if (savedPos >= MIN_SAVE_POSITION_MS && (duration <= 0L || savedPos < duration - 10_000L)) {
            exo.seekTo(savedPos)
            Toast.makeText(
                this,
                "Reanudando en ${formatTime(savedPos)}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = ms / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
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
        view.scaleX = 1.0f
        view.scaleY = 1.0f
        view.requestLayout()
        view.invalidate()

        val label = "Pantalla: ${resizeNames[resizeIndex]}"
        button?.text = label
        applyTvButtonStyle(btnResize, selected = resizeIndex != 0)
        Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
    }

    private fun updateAudioBadge(tracks: Tracks) {
        var activeAudio = "Auto"
        var hasSubs = false

        for (group in tracks.groups) {
            if (group.type == C.TRACK_TYPE_AUDIO) {
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) {
                        val fmt = group.getTrackFormat(i)
                        val lang = fmt.language?.uppercase() ?: "UND"
                        activeAudio = lang
                    }
                }
            } else if (group.type == C.TRACK_TYPE_TEXT) {
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) hasSubs = true
                }
            }
        }

        btnTracks.text = if (hasSubs) "Audio: $activeAudio | Sub: ON" else "Audio: $activeAudio"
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
            updateAudioBadge(exo.currentTracks)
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
                    val channels = if (type == C.TRACK_TYPE_AUDIO && format.channelCount > 0) {
                        " ${format.channelCount}ch"
                    } else {
                        ""
                    }
                    val codec = format.codecs?.substringBefore(".")?.uppercase()?.let { " [$it]" } ?: ""
                    val selectedMark = if (group.isTrackSelected(i)) " ✓" else ""

                    trackNames.add("$typeLabel: $label ($lang)$channels$codec$selectedMark")
                    trackActions.add {
                        exo.trackSelectionParameters = exo.trackSelectionParameters
                            .buildUpon()
                            .clearOverridesOfType(type)
                            .setTrackTypeDisabled(type, false)
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                            .build()
                        updateAudioBadge(exo.currentTracks)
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
        savePlaybackProgress()
        setIntent(intent)
        val nextUrl = intent.getStringExtra(EXTRA_STREAM_URL).orEmpty().trim()
        if (nextUrl.isNotBlank()) {
            loadMedia(intent, forceReload = false)
        }
    }

    private fun createPlayer(playerView: PlayerView): ExoPlayer {
        // Hardware primero, con FFmpeg y fallback activados para Hi10P, FLAC, EAC3 y DTS
        val renderersFactory = DefaultRenderersFactory(this).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            setEnableDecoderFallback(true)
        }

        // Cliente OkHttp con timeouts amplios y redirecciones para enlaces de addons
        val okHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        val dataSourceFactory = OkHttpDataSource.Factory(okHttpClient)
            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")

        // Búfer ampliado y colchón de 80 MB para picos de bitrate en escenas rápidas de acción
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                50_000,  // minBufferMs
                150_000, // maxBufferMs (hasta 2.5 minutos de colchón)
                2_500,   // bufferForPlaybackMs
                5_000    // bufferForPlaybackAfterRebufferMs
            )
            .setTargetBufferBytes(80 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

        // Tunneled Playback para fluidez en acción y respeto a la pista por defecto del addon
        val selector = DefaultTrackSelector(this).apply {
            setParameters(
                buildUponParameters()
                    .setTunnelingEnabled(true)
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
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(dataSourceFactory))
            .setTrackSelector(selector)
            .setLoadControl(loadControl)
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            .setSeekBackIncrementMs(5_000L)
            .setSeekForwardIncrementMs(15_000L)
            .build()
            .also { exo ->
                exo.setAudioAttributes(audioAttributes, true)
                exo.addListener(playerListener)
                playerView.player = exo
            }
    }

    private fun loadMedia(sourceIntent: Intent, forceReload: Boolean) {
        val exo = player ?: return
        val url = sourceIntent.getStringExtra(EXTRA_STREAM_URL).orEmpty().trim()
        if (url.isBlank()) return

        if (!forceReload && url == currentUrl && exo.playbackState != Player.STATE_IDLE) {
            exo.playWhenReady = true
            return
        }
        currentUrl = url
        currentMediaKey = buildMediaKey(sourceIntent)
        hasRestoredProgress = false
        btnTracks.text = "Audio / Subs"

        val mediaItemBuilder = MediaItem.Builder().setUri(url)

        // Carga subtítulos externos si el addon los proporciona en el Intent
        val subUrl = sourceIntent.getStringExtra(EXTRA_SUBTITLE_URL).orEmpty().trim()
        if (subUrl.isNotBlank()) {
            val mimeType = when {
                subUrl.contains(".vtt", ignoreCase = true) -> MimeTypes.TEXT_VTT
                subUrl.contains(".ass", ignoreCase = true) || subUrl.contains(".ssa", ignoreCase = true) -> MimeTypes.TEXT_SSA
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(Uri.parse(subUrl))
                .setMimeType(mimeType)
                .setLanguage("spa")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            mediaItemBuilder.setSubtitleConfigurations(listOf(subtitleConfig))
        }

        exo.setMediaItem(mediaItemBuilder.build())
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
        progressHandler.removeCallbacks(saveProgressRunnable)
        savePlaybackProgress()
        player?.pause()
    }

    override fun onDestroy() {
        progressHandler.removeCallbacks(saveProgressRunnable)
        savePlaybackProgress()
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
        currentMediaKey = ""
    }
}
