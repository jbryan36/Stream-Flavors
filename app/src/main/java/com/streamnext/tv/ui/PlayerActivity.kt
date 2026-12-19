package com.streamnext.tv.ui

import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.PlayerView

class PlayerActivity : ComponentActivity() {

    companion object {
        private const val TAG = "StreamNextPlayer"
        const val EXTRA_STREAM_URL = "com.streamnext.tv.EXTRA_STREAM_URL"
        const val EXTRA_STREAM_TITLE = "com.streamnext.tv.EXTRA_STREAM_TITLE"
    }

    private var player: ExoPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val streamUrl = intent.getStringExtra(EXTRA_STREAM_URL).orEmpty()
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

        val renderersFactory = DefaultRenderersFactory(this).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        }

        val trackSelector = DefaultTrackSelector(this).apply {
            setParameters(
                buildUponParameters()
                    .setIgnoredTextSelectionFlags(0)
            )
        }

        val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setTrackSelector(trackSelector)
            .build()
            .also { exo ->
                playerView.player = exo
                exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        Log.e(TAG, "Error de reproducción (${error.errorCodeName}): ${error.message}", error)
                    }
                })
                exo.setMediaItem(MediaItem.fromUri(streamUrl))
                exo.prepare()
                exo.playWhenReady = true
            }
        player = exoPlayer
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
        releasePlayer()
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }

    private fun releasePlayer() {
        player?.release()
        player = null
    }
}
