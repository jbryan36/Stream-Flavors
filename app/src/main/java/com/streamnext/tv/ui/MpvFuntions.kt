package com.streamnext.tv.ui

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.abs

class MpvFunctions(
    private val context: Context,
    private val container: FrameLayout,
    private val exoPlayerView: View?,
    private val tvUi: PlayerTvUi,
    private val memory: TrackMemory,
    private val onShowOsd: (String) -> Unit,
    private val onShowControls: (Boolean) -> Unit,
    private val onResetHideTimer: () -> Unit,
    private val onUpdateSkipSegment: (Long, Long) -> Unit,
    private val onKeepScreenOn: (Boolean) -> Unit = {}
) {
    private var engine: MpvPlayerEngine? = null
    var isActive: Boolean = false
        private set

    private var keySeekStartPos = -1L
    private var keySeekAccumulated = 0L

    fun start(
        url: String,
        headers: Map<String, String> = emptyMap(),
        positionMs: Long = 0L,
        autoPlay: Boolean = true,
        subtitleUrl: String = ""
    ) {
        val currentEngine = engine ?: MpvPlayerEngine(
            context = context,
            container = container,
            exoPlayerView = exoPlayerView
        ).also { engine = it }

        currentEngine.play(url, headers)

        if (subtitleUrl.isNotBlank()) {
            currentEngine.addExternalSubtitle(subtitleUrl)
        }
        if (positionMs > 0L) {
            currentEngine.seekTo(positionMs)
        }
        if (!autoPlay) {
            currentEngine.pause()
        }

        isActive = true
        onKeepScreenOn(autoPlay)
        onShowControls(autoPlay)
    }

    fun release() {
        isActive = false
        engine?.release()
        engine = null
        keySeekStartPos = -1L
        keySeekAccumulated = 0L
        onKeepScreenOn(false)
    }

    fun isPlaying(): Boolean = isActive && (engine?.isPaused() == false)

    fun pause() {
        engine?.pause()
        onKeepScreenOn(false)
    }

    fun seekTo(positionMs: Long) {
        engine?.seekTo(positionMs)
    }

    fun seekBy(deltaMs: Long) {
        val eng = engine ?: return
        val target = eng.seekBy(deltaMs)
        val dur = eng.getDuration()
        if (dur > 0L) tvUi.updateTimes(target, dur, eng.getSpeed())
    }

    fun getCurrentPosition(): Long = engine?.getCurrentPosition() ?: 0L
    fun getDuration(): Long = engine?.getDuration() ?: 0L
    fun getSpeed(): Float = engine?.getSpeed() ?: 1.0f

    fun tickUi() {
        val eng = engine ?: return
        if (!isActive) return
        val pos = eng.getCurrentPosition()
        val dur = eng.getDuration()
        if (dur > 0L) {
            tvUi.updateTimes(pos, dur, eng.getSpeed())
            onUpdateSkipSegment(pos, dur)
        }
    }

    fun onSeekBarChanged(progress: Int) {
        val eng = engine ?: return
        val dur = eng.getDuration()
        if (dur > 0L) {
            val newPos = (dur * progress) / 1000L
            eng.seekTo(newPos)
            tvUi.updateTimes(newPos, dur, eng.getSpeed())
        }
    }

    fun clearKeySeekAccumulator() {
        keySeekStartPos = -1L
        keySeekAccumulated = 0L
    }

    fun handleKeyDown(keyCode: Int): Boolean {
        val eng = engine ?: return false
        if (!isActive) return false

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (!tvUi.isVisible && tvUi.floatingSkipButton.visibility == View.VISIBLE) {
                    tvUi.floatingSkipButton.performClick()
                    return true
                }
                eng.togglePause()
                val playing = !eng.isPaused()
                onKeepScreenOn(playing)
                onShowControls(playing)
                return true
            }
        }

        if (!tvUi.isVisible) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    performStepSeek(eng, +10_000L)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    performStepSeek(eng, -10_000L)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> {
                    onShowControls(true)
                    return true
                }
            }
        } else {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                tvUi.hideControls()
                return true
            }
            onResetHideTimer()
        }
        return false
    }

    private fun performStepSeek(eng: MpvPlayerEngine, deltaMs: Long) {
        if (keySeekStartPos < 0L) {
            keySeekStartPos = eng.getCurrentPosition()
            keySeekAccumulated = 0L
        }
        keySeekAccumulated += deltaMs
        val maxDur = eng.getDuration().takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = (keySeekStartPos + keySeekAccumulated).coerceIn(0L, maxDur)
        eng.seekTo(target)

        val sign = if (keySeekAccumulated >= 0L) "+" else "-"
        val diffFormatted = PlayerTvUi.formatMillis(abs(keySeekAccumulated))
        val targetFormatted = PlayerTvUi.formatMillis(target)
        onShowOsd("$sign$diffFormatted\n$targetFormatted")
    }

    // --- Helpers para PlayerSettingsDrawer ---
    fun getVideoSummary(): String = engine?.getVideoSummary() ?: "Auto"
    fun getAudioSummary(): String = engine?.getAudioSummary() ?: "Por defecto"
    fun getSubtitleSummary(): String = engine?.getSubtitleSummary() ?: "Desactivados"
    fun currentResizeName(): String = engine?.currentResizeName() ?: "Ajustar"

    fun cycleResizeMode() {
        val name = engine?.cycleResizeMode() ?: return
        onShowOsd("Pantalla: $name")
    }

    fun buildTrackItems(
        isAudio: Boolean,
        showKey: String,
        onBack: () -> Unit,
        onDone: () -> Unit
    ): List<PlayerSettingsDrawer.SettingItem> {
        val eng = engine ?: return emptyList()
        val mpvType = if (isAudio) "audio" else "sub"
        val tracks = eng.getTracks().filter { it.type == mpvType }
        val items = mutableListOf<PlayerSettingsDrawer.SettingItem>()

        items.add(
            PlayerSettingsDrawer.SettingItem("back", "←", "Volver", hasSubmenu = false) { onBack() }
        )

        if (!isAudio) {
            val isOff = tracks.none { it.selected }
            items.add(
                PlayerSettingsDrawer.SettingItem("sub_off", if (isOff) "✓" else "", "Desactivados", hasSubmenu = false) {
                    eng.selectSubtitleTrack(null)
                    memory.rememberSubtitle(showKey, null, disabled = true)
                    onDone()
                }
            )
        }

        tracks.forEach { track ->
            val label = track.lang.uppercase().ifBlank { track.title.ifBlank { "Pista #${track.id}" } }
            val details = listOf(track.title, track.codec)
                .filter { it.isNotBlank() && !it.equals(label, ignoreCase = true) }
                .joinToString(" · ")
                .ifBlank { null }

            items.add(
                PlayerSettingsDrawer.SettingItem(
                    id = "mpv_track_${track.id}",
                    icon = if (track.selected) "✓" else "",
                    title = label,
                    subtitle = details,
                    hasSubmenu = false
                ) {
                    if (isAudio) {
                        eng.selectAudioTrack(track.id)
                        if (track.lang.isNotBlank()) memory.rememberAudio(showKey, track.lang)
                    } else {
                        eng.selectSubtitleTrack(track.id)
                        memory.rememberSubtitle(showKey, track.lang.ifBlank { null }, disabled = false)
                    }
                    onDone()
                }
            )
        }
        return items
    }
}
