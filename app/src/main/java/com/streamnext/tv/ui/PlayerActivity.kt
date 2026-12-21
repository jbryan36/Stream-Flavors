package com.streamnext.tv.ui

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout

class PlayerActivity : ComponentActivity() {

    companion object {
        private const val TAG = "StreamNextPlayer"
        const val EXTRA_STREAM_URL = "com.streamnext.tv.EXTRA_STREAM_URL"
        const val EXTRA_STREAM_TITLE = "com.streamnext.tv.EXTRA_STREAM_TITLE"
    }

    private var player: ExoPlayer? = null
    private var currentUrl: String = ""

    private var playerView: PlayerView? = null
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

        val playerView = PlayerView(this).apply {
            keepScreenOn = true
            useController = true
        }
        setContentView(playerView)

        val exoPlayer = createPlayer(playerView)
        player = exoPlayer
        loadMedia(streamUrl, forceReload = true)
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
                exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        Log.e(
                            TAG,
                            "Error de reproducción (${error.errorCodeName}): ${error.message}",
                            error
                        )
                    }
                })
            }
    }

    private fun loadMedia(url: String, forceReload: Boolean) {
        val exo = player ?: return
        if (!forceReload && url == currentUrl && exo.playbackState != Player.STATE_IDLE) {
            Log.d(TAG, "Misma URL ya cargada; se omite reinicio")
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
        if (exo != null) {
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
        player?.release()
        player = null
        currentUrl = ""
    }
}
