package com.streamnext.tv.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import com.streamnext.tv.ui.PlayerSettingsDrawer
import com.streamnext.tv.ui.PlayerNetwork

class MpvActivity : ComponentActivity() {

    companion object {
        const val EXTRA_START_POSITION_MS = "com.streamnext.tv.EXTRA_START_POSITION_MS"
        private const val CONTROLS_TIMEOUT_MS = 5000L
    }

    private lateinit var tvUi: PlayerTvUi
    private lateinit var memory: TrackMemory
    private lateinit var rootFrame: FrameLayout
    private lateinit var playerContainer: FrameLayout
    private lateinit var nextOverlay: com.streamnext.tv.next.NextOverlay
    private lateinit var settingsDrawer: PlayerSettingsDrawer
    private lateinit var layoutHelper: MpvDrawerLayoutHelper
    private var engine: MpvPlayerEngine? = null

    private val backgroundExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentUrl: String = ""
    private var sourceNames = listOf<String>()
    private var sourceUrls = listOf<String>()
    private var mediaIdentity: MediaIdentity? = null
    private var initialPositionApplied = false

    private val skipSegments = mutableListOf<SkipSegments.Segment>()
    private var activeSkipSegment: SkipSegments.Segment? = null
    private var dismissedSkipSegment: SkipSegments.Segment? = null
    private var skipShownAtMs = 0L

    private var keySeekStartPos = -1L
    private var keySeekAccumulated = 0L
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var mediaSession: MediaSession? = null
    private var hdmiDeviceCallback: AudioDeviceCallback? = null

    private val hideControlsRunnable = Runnable { tvUi.hideControls() }
    private val clearOsdRunnable = Runnable {
        tvUi.hideOsd()
        keySeekStartPos = -1L
        keySeekAccumulated = 0L
    }

    private val uiTicker = object : Runnable {
        override fun run() {
            val eng = engine
            if (eng != null) {
                val pos = eng.getCurrentPosition()
                val dur = eng.getDuration()
                if (dur > 0L) {
                    if (!initialPositionApplied) {
                        initialPositionApplied = true
                        val startPos = PlaybackSession.resumePositionMs.takeIf { it > 0L }
                            ?: intent.getLongExtra(EXTRA_START_POSITION_MS, -1L).takeIf { it > 0L }
                            ?: memory.getProgress(getMediaKey())
                        PlaybackSession.resumePositionMs = 0L
                        if (startPos > 0L) {
                            eng.seekTo(startPos)
                            Toast.makeText(
                                this@MpvActivity,
                                "Reanudando en ${PlayerTvUi.formatMillis(startPos)}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        fetchSkipSegments(dur)
                    }
                    tvUi.updateTimes(pos, dur, eng.getSpeed())
                    updateSkipSegmentState(pos, dur)
                }
            }
            mainHandler.postDelayed(this, 500L)
        }
    }

    private val progressSaverTicker = object : Runnable {
        override fun run() {
            saveCurrentProgress()
            mainHandler.postDelayed(this, 15_000L)
        }
    }

@Suppress("DEPRECATION")
private val legacyAudioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
    when (focusChange) {
        AudioManager.AUDIOFOCUS_LOSS,
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
            hasAudioFocus = false
            engine?.pause()
            updateMediaSessionPlaybackState(paused = true)
        }
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
            // En libmpv el ducking por volumen de app no es tan limpio como en Exo;
            // si prefieres no bajar volumen, mantén reproducción o pausa según tu gusto.
        }
        AudioManager.AUDIOFOCUS_GAIN -> {
            hasAudioFocus = true
            updateMediaSessionPlaybackState(paused = engine?.isPaused() == true)
        }
    }
}

private fun initMediaSession() {
    if (mediaSession != null) return
    mediaSession = MediaSession(this, "StreamNextMpvSession").apply {
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() {
                if (requestMpvAudioFocus()) {
                    engine?.resume()
                    updateMediaSessionPlaybackState(paused = false)
                }
            }

            override fun onPause() {
                engine?.pause()
                updateMediaSessionPlaybackState(paused = true)
            }

            override fun onSeekTo(pos: Long) {
                engine?.seekTo(pos)
                updateMediaSessionPlaybackState(paused = engine?.isPaused() == true)
            }

            override fun onFastForward() {
                engine?.seekBy(10_000L)
            }

            override fun onRewind() {
                engine?.seekBy(-10_000L)
            }
        })
        isActive = true
    }
}

private fun updateMediaMetadata(title: String, durationMs: Long) {
    val meta = MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, title.ifBlank { "Reproducción" })
        .apply {
            if (durationMs > 0L) {
                putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
            }
        }
        .build()
    mediaSession?.setMetadata(meta)
}

private fun updateMediaSessionPlaybackState(paused: Boolean) {
    val state = if (paused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
    val pos = engine?.getCurrentPosition() ?: 0L
    val actions = PlaybackState.ACTION_PLAY or
        PlaybackState.ACTION_PAUSE or
        PlaybackState.ACTION_PLAY_PAUSE or
        PlaybackState.ACTION_SEEK_TO or
        PlaybackState.ACTION_FAST_FORWARD or
        PlaybackState.ACTION_REWIND
    val playbackState = PlaybackState.Builder()
        .setActions(actions)
        .setState(state, pos, if (paused) 0f else (engine?.getSpeed() ?: 1f))
        .build()
    mediaSession?.setPlaybackState(playbackState)
}

@Suppress("DEPRECATION")
private fun requestMpvAudioFocus(): Boolean {
    val am = audioManager ?: (getSystemService(AUDIO_SERVICE) as AudioManager).also { audioManager = it }
    if (hasAudioFocus) return true

    val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(legacyAudioFocusListener, mainHandler)
            .build()
        audioFocusRequest = req
        am.requestAudioFocus(req)
    } else {
        am.requestAudioFocus(
            legacyAudioFocusListener,
            AudioManager.STREAM_MUSIC,
            AudioManager.AUDIOFOCUS_GAIN
        )
    }

    hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    return hasAudioFocus
}

@Suppress("DEPRECATION")
private fun abandonMpvAudioFocus() {
    val am = audioManager ?: return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        audioFocusRequest = null
    } else {
        am.abandonAudioFocus(legacyAudioFocusListener)
    }
    hasAudioFocus = false
}

private fun detectHdmiPassthroughEncodings(): Set<Int> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return emptySet()
    val am = audioManager ?: (getSystemService(AUDIO_SERVICE) as AudioManager).also { audioManager = it }
    val hdmiTypes = buildSet {
        add(AudioDeviceInfo.TYPE_HDMI)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            add(AudioDeviceInfo.TYPE_HDMI_ARC)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(AudioDeviceInfo.TYPE_HDMI_EARC)
        }
    }
    val supported = linkedSetOf<Int>()
    am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .filter { it.type in hdmiTypes }
        .forEach { device ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                device.encodings.forEach { enc ->
                    when (enc) {
                        AudioFormat.ENCODING_AC3,
                        AudioFormat.ENCODING_E_AC3,
                        AudioFormat.ENCODING_E_AC3_JOC,
                        AudioFormat.ENCODING_DTS,
                        AudioFormat.ENCODING_DTS_HD,
                        AudioFormat.ENCODING_DOLBY_TRUEHD -> supported.add(enc)
                    }
                }
            }
        }
    return supported
}

private fun registerHdmiDeviceCallback(onChanged: (Set<Int>) -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || hdmiDeviceCallback != null) return
    val am = audioManager ?: (getSystemService(AUDIO_SERVICE) as AudioManager).also { audioManager = it }
    val cb = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            onChanged(detectHdmiPassthroughEncodings())
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            onChanged(detectHdmiPassthroughEncodings())
        }
    }
    hdmiDeviceCallback = cb
    am.registerAudioDeviceCallback(cb, mainHandler)
}

private fun releaseAudioSessionAndCallbacks() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        hdmiDeviceCallback?.let { audioManager?.unregisterAudioDeviceCallback(it) }
    }
    hdmiDeviceCallback = null
    abandonMpvAudioFocus()
    mediaSession?.isActive = false
    mediaSession?.release()
    mediaSession = null
}
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val streamUrl = intent.getStringExtra(PlayerActivity.EXTRA_STREAM_URL)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: PlaybackSession.currentUrl.trim()

        if (streamUrl.isBlank()) {
            finish()
            return
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        memory = TrackMemory(this)

        playerContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        tvUi = PlayerTvUi(this)
        tvUi.attachToRoot(playerContainer)

nextOverlay = com.streamnext.tv.next.NextOverlay(
    rootContainer = playerContainer,
    onLaunchStremioLink = { stremioUri ->
        saveCurrentProgress()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(stremioUri)).apply {
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(intent)
        finish()
    },
    onVisibilityChanged = { visible ->
        if (visible) {
            mainHandler.removeCallbacks(hideControlsRunnable)
            tvUi.hideControls()
        } else {
            showControlsWithTimeout(autoHide = true)
        }
    }
)

        settingsDrawer = PlayerSettingsDrawer(this) {
            // Esto se ejecuta automáticamente cuando termina la animación de cierre (260ms)
            layoutHelper.applyDrawerState(false, engine)
            showControlsWithTimeout(autoHide = true)
        }.apply {
            scaleVideo = false
        }

        layoutHelper = MpvDrawerLayoutHelper(
            this,
            playerContainer,
            settingsDrawer.container
        )

        setupUiListeners()
        setContentView(layoutHelper.rootView)
        initMediaSession()
        registerHdmiDeviceCallback { _ -> }
        startPlayback(intent)
    }

    private fun startPlayback(sourceIntent: Intent) {
        val url = sourceIntent.getStringExtra(PlayerActivity.EXTRA_STREAM_URL)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: PlaybackSession.currentUrl.trim()
        if (url.isBlank()) return

        currentUrl = url
        sourceNames = sourceIntent.getStringArrayListExtra(PlayerActivity.EXTRA_SOURCE_NAMES)
            ?: PlaybackSession.sourceNames
        sourceUrls = sourceIntent.getStringArrayListExtra(PlayerActivity.EXTRA_SOURCE_URLS)
            ?: PlaybackSession.sourceUrls
        initialPositionApplied = false
        skipSegments.clear()
        activeSkipSegment = null
        dismissedSkipSegment = null
        tvUi.floatingSkipButton.visibility = View.GONE

        val uri = Uri.parse(url)
        mediaIdentity = MediaIdentity.fromUri(uri)
        val fallbackTitle = sourceIntent.getStringExtra(PlayerActivity.EXTRA_STREAM_TITLE)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: PlaybackSession.streamTitle.trim()
        tvUi.updateTitle(mediaIdentity, fallbackTitle)
        val id = mediaIdentity
val tt = id?.imdbId.orEmpty()
val isEp = id?.isEpisode() == true || Regex("(?i)S\\d+E\\d+|\\d+x\\d+").containsMatchIn(fallbackTitle)
if (::nextOverlay.isInitialized) {
    val nextCtx = com.streamnext.tv.next.NextSession.captureFromIntent(
    intent = sourceIntent,
    streamUrl = url,
    rawTitle = title?.toString().orEmpty()
)
nextOverlay.bindMedia(
    imdbId = nextCtx.imdbId,
    mediaType = nextCtx.mediaType,
    rawTitle = nextCtx.title,
    season = nextCtx.season,
    currentEpisode = nextCtx.episode
)

}


        engine?.release()
        val mpv = MpvPlayerEngine(this, playerContainer, null)
        engine = mpv
        mpv.play(url)

        val subUrl = sourceIntent.getStringExtra(PlayerActivity.EXTRA_SUBTITLE_URL)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: PlaybackSession.subtitleUrl.trim()
        if (subUrl.isNotBlank()) {
            mpv.addExternalSubtitle(subUrl)
        }

        requestMpvAudioFocus()
        updateMediaMetadata(fallbackTitle, 0L)
        updateMediaSessionPlaybackState(paused = false)
        showControlsWithTimeout(autoHide = true)
    }

    private fun setupUiListeners() {
        tvUi.btnSkip85.setOnClickListener {
            engine?.seekBy(85_000L)
            showOsdMessage("+01:25")
            resetHideTimer()
        }

        tvUi.floatingSkipButton.setOnClickListener {
            val seg = activeSkipSegment ?: return@setOnClickListener
            dismissedSkipSegment = seg
            tvUi.floatingSkipButton.visibility = View.GONE
            val dur = engine?.getDuration() ?: 0L
            val target = if (seg.endMs < 0L) dur else seg.endMs
            if (target > 0L) {
                engine?.seekTo(target)
                showOsdMessage(seg.kind.label)
            }
        }

        tvUi.btnSettings.setOnClickListener {
            toggleSettingsDrawer(true)
        }

        tvUi.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val eng = engine ?: return
                val dur = eng.getDuration()
                if (dur > 0L) {
                    val newPos = (dur * progress) / 1000L
                    eng.seekTo(newPos)
                    tvUi.updateTimes(newPos, dur, eng.getSpeed())
                }
                resetHideTimer()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                tvUi.setScrubbingState(true)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                tvUi.setScrubbingState(false)
            }
        })
    }

    private fun toggleSettingsDrawer(open: Boolean) {
        if (open) {
            mainHandler.removeCallbacks(hideControlsRunnable)
            tvUi.hideControls()
            tvUi.floatingSkipButton.visibility = View.GONE
            layoutHelper.applyDrawerState(true, engine)
            openMainSettingsMenu()
        } else {
            if (settingsDrawer.isOpen) {
                settingsDrawer.hide() // Al terminar los 260ms llama a onClose arriba
            } else {
                layoutHelper.applyDrawerState(false, engine)
                showControlsWithTimeout(autoHide = true)
            }
        }
    }

    private fun openMainSettingsMenu(focusItemId: String? = null) {
        val eng = engine ?: return
        val items = mutableListOf<PlayerSettingsDrawer.SettingItem>()

        if (sourceUrls.size > 1) {
            val idx = sourceUrls.indexOf(currentUrl)
            val srcName = sourceNames.getOrNull(idx) ?: "Fuente ${idx + 1}"
            items.add(
                PlayerSettingsDrawer.SettingItem("sources", "☰", "Fuentes / Enlaces", srcName, true) {
                    openSourcesSubmenu()
                }
            )
        }

        items.add(
            PlayerSettingsDrawer.SettingItem("subtitles", "☷", "Subtítulos", eng.getSubtitleSummary(), true) {
                openTrackSubmenu(isAudio = false, title = "Subtítulos")
            }
        )

        items.add(
            PlayerSettingsDrawer.SettingItem("audio", "♪", "Audio", eng.getAudioSummary(), true) {
                openTrackSubmenu(isAudio = true, title = "Audio")
            }
        )

        items.add(
            PlayerSettingsDrawer.SettingItem("resize", "⤢", "Ajustar pantalla", eng.currentResizeName(), false) {
                val modeName = eng.cycleResizeMode()
                showOsdMessage("Pantalla: $modeName")
openMainSettingsMenu("resize")
}
)
items.add(
PlayerSettingsDrawer.SettingItem("info", "ⓘ", "Info del stream", eng.getVideoSummary(), true) {
openStreamInfoSubmenu()
}
)
items.add(
PlayerSettingsDrawer.SettingItem("engine", "⚙", "Motor de reproducción", "MPV", true) {
openEngineSubmenu()
}
)
items.add(
PlayerSettingsDrawer.SettingItem("external", "↗", "Reproductor externo", "Abrir en Just Player / VLC", false) {
toggleSettingsDrawer(false)
openInExternalPlayer()
}
)
settingsDrawer.show("Configuración", items, delayMs = 240L, focusItemId = focusItemId)
}
private fun openTrackSubmenu(isAudio: Boolean, title: String) {
val eng = engine ?: return
val showKey = getShowKey()
val type = if (isAudio) "audio" else "sub"
val tracks = eng.getTracks().filter { it.type == type }
val items = mutableListOf<PlayerSettingsDrawer.SettingItem>()
items.add(
PlayerSettingsDrawer.SettingItem("back", "←", "Volver", hasSubmenu = false) { openMainSettingsMenu() }
)
if (!isAudio) {
val isOff = tracks.none { it.selected }
items.add(
PlayerSettingsDrawer.SettingItem("sub_off", if (isOff) "✓" else "", "Desactivados", hasSubmenu = false) {
eng.selectSubtitleTrack(null)
memory.rememberSubtitle(showKey, null, disabled = true)
openMainSettingsMenu()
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
openMainSettingsMenu()
}
)
}
settingsDrawer.show(title, items)
}
private fun openEngineSubmenu() {
val items = listOf(
PlayerSettingsDrawer.SettingItem("back", "←", "Volver", hasSubmenu = false) { openMainSettingsMenu("engine") },
PlayerSettingsDrawer.SettingItem("engine_exo", "", "ExoPlayer", subtitle = "Cambiar a Media3", hasSubmenu = false) {
switchBackToExoPlayer()
},
PlayerSettingsDrawer.SettingItem("engine_mpv", "✓", "MPV", subtitle = "Motor actual", hasSubmenu = false) {
openMainSettingsMenu("engine")
}
)
settingsDrawer.show("Motor de reproducción", items)
}
private fun switchBackToExoPlayer() {
saveCurrentProgress()
PlaybackSession.setPreferredEngine(this, "EXOPLAYER")
PlaybackSession.resumePositionMs = engine?.getCurrentPosition() ?: 0L
val back = Intent(this, PlayerActivity::class.java).apply {
putExtra(PlayerActivity.EXTRA_STREAM_URL, currentUrl)
putExtra(
PlayerActivity.EXTRA_STREAM_TITLE,
intent.getStringExtra(PlayerActivity.EXTRA_STREAM_TITLE).orEmpty()
)
putExtra(
PlayerActivity.EXTRA_SUBTITLE_URL,
intent.getStringExtra(PlayerActivity.EXTRA_SUBTITLE_URL).orEmpty()
)
putStringArrayListExtra(PlayerActivity.EXTRA_SOURCE_NAMES, ArrayList(sourceNames))
putStringArrayListExtra(PlayerActivity.EXTRA_SOURCE_URLS, ArrayList(sourceUrls))
}
startActivity(back)
@Suppress("DEPRECATION")
overridePendingTransition(0, 0)
finish()
}
private fun openStreamInfoSubmenu() {
val eng = engine ?: return
val displayHz: Float = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
display?.mode?.refreshRate ?: 60f
} else {
@Suppress("DEPRECATION")
windowManager.defaultDisplay.refreshRate
}).toFloat()
val hzText = String.format(Locale.US, "%.3f Hz", displayHz)
val items = listOf(
PlayerSettingsDrawer.SettingItem("back", "←", "Volver", hasSubmenu = false) { openMainSettingsMenu() },
PlayerSettingsDrawer.SettingItem("v_info", "HD", "Video", eng.getVideoSummary(), hasSubmenu = false) {},
PlayerSettingsDrawer.SettingItem("hz_info", "⤢", "Tasa de refresco TV", hzText, hasSubmenu = false) {},
PlayerSettingsDrawer.SettingItem("drop_info", "⚠", "Frames perdidos", eng.droppedFrames().toString(), hasSubmenu = false) {},
PlayerSettingsDrawer.SettingItem("a_info", "♪", "Pista de audio", eng.getAudioSummary(), hasSubmenu = false) {}
)
settingsDrawer.show("Info del stream", items)
}
private fun openSourcesSubmenu() {
val items = mutableListOf<PlayerSettingsDrawer.SettingItem>()
items.add(PlayerSettingsDrawer.SettingItem("back", "←", "Volver", hasSubmenu = false) { openMainSettingsMenu() })
sourceUrls.forEachIndexed { index, url ->
val name = sourceNames.getOrNull(index)?.takeIf { it.isNotBlank() } ?: "Enlace #${index + 1}"
val isCurrent = (url == currentUrl)
items.add(
PlayerSettingsDrawer.SettingItem(
id = "src_$index",
icon = if (isCurrent) "✓" else "",
title = name,
subtitle = if (isCurrent) "Reproduciendo ahora" else null,
hasSubmenu = false
) {
if (!isCurrent) {
    saveCurrentProgress()
    currentUrl = url
    initialPositionApplied = false
    PlaybackSession.switchSource(url, 0L)

    val subUrl = intent.getStringExtra(PlayerActivity.EXTRA_SUBTITLE_URL)
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: PlaybackSession.subtitleUrl.trim().takeIf { it.isNotBlank() }

    engine?.switchSource(
        newUrl = url,
        subtitleUrl = subUrl
    )
    showOsdMessage("Cambiando a: $name")
}
toggleSettingsDrawer(false)
}
)
}
settingsDrawer.show("Seleccionar Fuente", items)
}
private fun openInExternalPlayer() {
if (currentUrl.isBlank()) return
engine?.pause()
val title = intent.getStringExtra(PlayerActivity.EXTRA_STREAM_TITLE).orEmpty()
val base = Intent(Intent.ACTION_VIEW).apply {
setDataAndType(Uri.parse(currentUrl), "video/*")
putExtra(Intent.EXTRA_TITLE, title)
addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
val preferred = listOf("com.brouken.player", "org.videolan.vlc", "com.mxtech.videoplayer.ad")
val installed = preferred.firstOrNull { pkg -> runCatching { packageManager.getPackageInfo(pkg, 0) }.isSuccess }
val launch = if (installed != null) Intent(base).setPackage(installed) else Intent.createChooser(base, "Abrir con")
try {
startActivity(launch)
} catch (_: ActivityNotFoundException) {
showOsdMessage("No hay reproductor externo instalado")
}
}
override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
if (settingsDrawer.isOpen) {
if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
toggleSettingsDrawer(false)
return true
}
return super.onKeyDown(keyCode, event)
}
val eng = engine ?: return super.onKeyDown(keyCode, event)
when (keyCode) {
KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
if (!tvUi.isVisible && tvUi.floatingSkipButton.visibility == View.VISIBLE) {
tvUi.floatingSkipButton.performClick()
return true
}
eng.togglePause()
val playing = !eng.isPaused()
if (playing) {
    requestMpvAudioFocus()
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
} else {
    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
}
updateMediaSessionPlaybackState(paused = !playing)
showControlsWithTimeout(autoHide = playing)
return true
}
}
if (::nextOverlay.isInitialized && nextOverlay.isVisible) {
    if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_DPAD_UP) {
        nextOverlay.hide()
        return true
    }
    return super.onKeyDown(keyCode, event)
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
showControlsWithTimeout(autoHide = true)
return true
}
}
} else {
if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && ::nextOverlay.isInitialized) {
    val focused = currentFocus
    val nextDown = focused?.focusSearch(View.FOCUS_DOWN)
    if (nextDown == null || nextDown == focused) {
        nextOverlay.show()
        return true
    }
}
if (keyCode == KeyEvent.KEYCODE_BACK) {
tvUi.hideControls()
return true
}
resetHideTimer()
}
return super.onKeyDown(keyCode, event)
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
showOsdMessage("$sign$diffFormatted\n$targetFormatted")
}
private fun fetchSkipSegments(durationMs: Long) {
val identity = mediaIdentity ?: return
if (identity.imdbId == null) return
backgroundExecutor.execute {
val found = runCatching { SkipSegments.fromTheIntroDb(identity, durationMs) }.getOrDefault(emptyList())
if (found.isNotEmpty()) {
mainHandler.post {
if (mediaIdentity == identity) {
skipSegments.clear()
skipSegments.addAll(found)
}
}
}
}
}
private fun updateSkipSegmentState(positionMs: Long, durationMs: Long) {
val current = skipSegments.firstOrNull { it.contains(positionMs, durationMs) }
if (current != activeSkipSegment) {
activeSkipSegment = current
skipShownAtMs = SystemClock.uptimeMillis()
}
val shouldShow = current != null && current != dismissedSkipSegment && !tvUi.isVisible &&
(SystemClock.uptimeMillis() - skipShownAtMs) < 15_000L
if (shouldShow && current != null) {
tvUi.floatingSkipButton.text = current.kind.label
if (tvUi.floatingSkipButton.visibility != View.VISIBLE) {
tvUi.floatingSkipButton.alpha = 0f
tvUi.floatingSkipButton.visibility = View.VISIBLE
tvUi.floatingSkipButton.animate().alpha(1f).setDuration(200L).start()
}
} else if (tvUi.floatingSkipButton.visibility == View.VISIBLE) {
tvUi.floatingSkipButton.visibility = View.GONE
}
}
private fun getMediaKey(): String {
val id = mediaIdentity
if (id != null && !id.imdbId.isNullOrBlank()) {
return if (id.isEpisode()) "${id.imdbId}_s${id.season}e${id.episode}" else id.imdbId
}
val title = intent.getStringExtra(PlayerActivity.EXTRA_STREAM_TITLE).orEmpty().trim()
val raw = if (title.isNotBlank()) title else currentUrl.substringBefore("?")
return raw.hashCode().toString()
}
private fun getShowKey(): String {
val id = mediaIdentity
if (id != null && !id.imdbId.isNullOrBlank()) return id.imdbId
val title = intent.getStringExtra(PlayerActivity.EXTRA_STREAM_TITLE).orEmpty().trim()
val baseTitle = title.replace(Regex("""(?i)[sS]\d+.*[eE]\d+.*"""), "").trim()
return if (baseTitle.isNotBlank()) baseTitle.hashCode().toString() else getMediaKey()
}
private fun saveCurrentProgress() {
val eng = engine ?: return
memory.saveProgress(getMediaKey(), eng.getCurrentPosition(), eng.getDuration())
}
private fun showControlsWithTimeout(autoHide: Boolean) {
tvUi.showControls(focusSeekBar = true)
mainHandler.removeCallbacks(hideControlsRunnable)
if (autoHide && engine?.isPaused() == false) {
mainHandler.postDelayed(hideControlsRunnable, CONTROLS_TIMEOUT_MS)
}
}
private fun resetHideTimer() {
mainHandler.removeCallbacks(hideControlsRunnable)
if (engine?.isPaused() == false) {
mainHandler.postDelayed(hideControlsRunnable, CONTROLS_TIMEOUT_MS)
}
}
private fun showOsdMessage(text: String) {
mainHandler.removeCallbacks(clearOsdRunnable)
tvUi.showOsd(text)
mainHandler.postDelayed(clearOsdRunnable, 1200L)
}
override fun onStart() {
super.onStart()
mainHandler.post(uiTicker)
mainHandler.postDelayed(progressSaverTicker, 15_000L)
}
override fun onStop() {
super.onStop()
mainHandler.removeCallbacks(uiTicker)
mainHandler.removeCallbacks(progressSaverTicker)
saveCurrentProgress()
engine?.pause()
updateMediaSessionPlaybackState(paused = true)
}
override fun onDestroy() {
mainHandler.removeCallbacksAndMessages(null)
backgroundExecutor.shutdownNow()
engine?.release()
engine = null
if (::nextOverlay.isInitialized) {
    nextOverlay.release()
    releaseAudioSessionAndCallbacks()
}
super.onDestroy()
}
}
