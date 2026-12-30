package com.streamnext.tv.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.animation.PathInterpolator
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.updateLayoutParams
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class MpvActivity : ComponentActivity() {

    companion object {
        const val EXTRA_START_POSITION_MS = "com.streamnext.tv.EXTRA_START_POSITION_MS"
        private const val CONTROLS_TIMEOUT_MS = 5000L
    }

    private lateinit var tvUi: PlayerTvUi
    private lateinit var memory: TrackMemory
    private lateinit var rootSplitLayout: LinearLayout
    private lateinit var playerContainer: FrameLayout
    private lateinit var holeMask: HoleMaskView
    private lateinit var settingsDrawer: PlayerSettingsDrawer
    private var playerShrunk = false
    private var holeAnim: ValueAnimator? = null
    //  private var pendingExpandCommit = false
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

        rootSplitLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(rootBackgroundColor)
        }

        playerContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        holeMask = HoleMaskView(this)
        holeMask.visibility = View.GONE
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        
        tvUi = PlayerTvUi(this)
        tvUi.attachToRoot(playerContainer)

        settingsDrawer = PlayerSettingsDrawer(this) {
            toggleSettingsDrawer(false)
        }

        rootSplitLayout.addView(
            playerContainer,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        )
        rootSplitLayout.addView(
            settingsDrawer.container,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.38f)
        )

        setupUiListeners()
        setContentView(rootSplitLayout)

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

    private val rootBackgroundColor = Color.parseColor("#121316")

    private inner class HoleMaskView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#121316")
            style = Paint.Style.FILL
        }
        private val path = Path()

        var holeLeft = 0f; var holeTop = 0f
        var holeRight = 0f; var holeBottom = 0f
        var holeRadius = 0f

        fun setHole(l: Float, t: Float, r: Float, b: Float, radius: Float) {
            holeLeft = l; holeTop = t; holeRight = r; holeBottom = b; holeRadius = radius
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            path.reset()
            path.fillType = Path.FillType.EVEN_ODD
            path.addRect(0f, 0f, w, h, Path.Direction.CW)                       // todo el fondo
            path.addRoundRect(holeLeft, holeTop, holeRight, holeBottom,
                holeRadius, holeRadius, Path.Direction.CW)                      // agujero
            canvas.drawPath(path, paint)
        }
    }

private fun toggleSettingsDrawer(open: Boolean) {
    val lp = playerContainer.layoutParams as LinearLayout.LayoutParams

    if (open) {
        if (playerShrunk) return

        val rootW = rootSplitLayout.width.toFloat()
        val rootH = rootSplitLayout.height.toFloat()
        val curW = playerContainer.width.toFloat()
        val curH = playerContainer.height.toFloat()

        mainHandler.removeCallbacks(hideControlsRunnable)
        tvUi.hideControls()
        tvUi.floatingSkipButton.visibility = View.GONE

        lp.width = 0
        lp.weight = 0.62f                       // ← valor real
        lp.setMargins(dp(28), dp(104), dp(22), dp(104))
        playerContainer.layoutParams = lp       // único relayout real de mpv

        rootSplitLayout.setBackgroundColor(Color.parseColor("#121316"))
        playerContainer.background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            setColor(Color.BLACK)
        }
        playerContainer.clipToOutline = true

        openMainSettingsMenu()

        playerShrunk = true
        val finalW = rootW * 0.62f - dp(50)
        val finalH = rootH - dp(208)

        holeMask.visibility = View.VISIBLE
        holeMask.setHole(0f, 0f, rootW, rootH, 0f)

        val s0 = if (finalW > 0f && curW > 0f) curW / finalW else 1f
        playerContainer.animate().cancel()
        playerContainer.pivotX = 0f
        playerContainer.pivotY = finalH / 2f
        playerContainer.scaleX = s0
        playerContainer.scaleY = s0
        playerContainer.translationX = -dp(28).toFloat()
        playerContainer.translationY = 0f

        animateHole(open = true, sFrom = s0)
    } else {
        // Cierre: hide() del drawer se encarga de su panel; aquí no hay estados pendientes
        if (settingsDrawer.isOpen) settingsDrawer.hide()
        if (!playerShrunk) return

        val rootW = rootSplitLayout.width.toFloat()
        val rootH = rootSplitLayout.height.toFloat()
        val curW = playerContainer.width.toFloat()
        val curH = playerContainer.height.toFloat()

        playerShrunk = false

        // Commit inmediato a pantalla completa (una sola reconfiguración de mpv)
        lp.width = 0
        lp.weight = 1f
        lp.setMargins(0, 0, 0, 0)
        playerContainer.layoutParams = lp

        // Compensación visual: misma tarjeta, ahora crece hasta 1
        val s1 = if (rootW > 0f && curW > 0f) curW / rootW else 1f
        playerContainer.animate().cancel()
        playerContainer.pivotX = 0f
        playerContainer.pivotY = 0f
        playerContainer.scaleX = s1
        playerContainer.scaleY = s1
        playerContainer.translationX = dp(28).toFloat()
        playerContainer.translationY = dp(104).toFloat()

        animateHole(open = false, sFrom = s1, curCardW = curW, curCardH = curH)
    }
}

private fun animateHole(
    open: Boolean,
    sFrom: Float,
    curCardW: Float = 0f,
    curCardH: Float = 0f
) {
    val rootW = rootSplitLayout.width.toFloat()
    val rootH = rootSplitLayout.height.toFloat()
    val finalW = rootW * 0.62f - dp(50)
    val finalH = rootH - dp(208)
    val marginL = dp(28).toFloat()
    val marginT = dp(104).toFloat()
    val radius = dp(22).toFloat()

    holeAnim?.cancel()
    holeAnim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 320
        startDelay = if (open) 120 else 0
        interpolator = if (open) PathInterpolator(0.2f, 0f, 0f, 1f)
                       else PathInterpolator(0.4f, 0f, 0.2f, 1f)
        addUpdateListener { va ->
            val f = if (open) va.animatedFraction else 1f - va.animatedFraction
            val s = sFrom + (1f - sFrom) * f

            playerContainer.scaleX = s
            playerContainer.scaleY = s

            if (open) {
                // visible rect de la tarjeta mientras crece
                val w = finalW * s
                val h = finalH * s
                val left = marginL - dp(28) * (1f - f)
                val top = marginT + finalH / 2f - h / 2f
                holeMask.setHole(left, top, left + w, top + h, radius * f)
            } else {
                // visible rect del contenedor ya a pantalla completa pero escalado
                val tx = dp(28).toFloat() * (1f - f)
                val ty = dp(104).toFloat() * (1f - f)
                holeMask.setHole(tx, ty, tx + rootW * s, ty + rootH * s, radius * f)
            }
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: Animator) {
                if (open) {
                    playerContainer.scaleX = 1f
                    playerContainer.scaleY = 1f
                    playerContainer.translationX = 0f
                    playerContainer.translationY = 0f
                    holeMask.setHole(marginL, marginT, marginL + finalW, marginT + finalH, radius)
                } else {
                    playerContainer.scaleX = 1f
                    playerContainer.scaleY = 1f
                    playerContainer.translationX = 0f
                    playerContainer.translationY = 0f
                    playerContainer.clipToOutline = false
                    holeMask.visibility = View.GONE
                    showControlsWithTimeout(autoHide = true)
                }
            }
        })
        start()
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
settingsDrawer.show("Configuración", items, delayMs = 120L, focusItemId = focusItemId)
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
val nextIntent = Intent(intent).apply { putExtra(PlayerActivity.EXTRA_STREAM_URL, url) }
setIntent(nextIntent)
startPlayback(nextIntent)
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
if (playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
showControlsWithTimeout(autoHide = playing)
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
showControlsWithTimeout(autoHide = true)
return true
}
}
} else {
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
val baseTitle = title.replace(Regex("(?i)[sS]\\d+.*[eE]\\d+.*"), "").trim()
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
private fun dp(value: Int): Int =
TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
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
}
override fun onDestroy() {
mainHandler.removeCallbacksAndMessages(null)
backgroundExecutor.shutdownNow()
engine?.release()
engine = null
super.onDestroy()
}
}
