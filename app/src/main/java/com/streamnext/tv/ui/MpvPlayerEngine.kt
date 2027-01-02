package com.streamnext.tv.ui

import android.content.Context
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.streamnext.tv.ui.MpvPlayerView

class MpvPlayerEngine(
    context: Context,
    private val container: FrameLayout,
    private val exoPlayerView: View? = null
) {
    data class MpvTrack(
        val id: Int,
        val type: String,
        val title: String,
        val lang: String,
        val codec: String,
        val selected: Boolean
    )

    private val mpvView = MpvPlayerView(context)

    init {
    mpvView.onIdleListener = { onMpvIdleEvent() }
    }
    private var initialized = false
    private var released = false
    private var previousExoVisibility: Int? = null

    private var pendingStreamUrl: String? = null
    private var pendingSubtitleUrl: String? = null
    private var pendingHeaders: Map<String, String> = emptyMap()
    private var isSwitchingSource = false

    private val panNames = arrayOf("Ajustar", "Estirar", "Zoom")
    private var resizeIndex = 0

    private fun attachView() {
        if (mpvView.parent === container) return
        (mpvView.parent as? ViewGroup)?.removeView(mpvView)
        container.addView(
            mpvView,
            0,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        exoPlayerView?.let { view ->
            previousExoVisibility = view.visibility
            view.visibility = View.GONE
        }
    }

    fun play(url: String, headers: Map<String, String> = emptyMap()) {
        check(!released) { "MpvPlayerEngine ya fue liberado" }
        require(url.isNotBlank()) { "La URL de reproducción está vacía" }
        attachView()
        mpvView.playStream(url = url, headers = headers)
        initialized = true
    }

    // ---> AQUÍ EN EL MEDIO <---
    fun switchSource(
        newUrl: String,
        subtitleUrl: String? = null,
        headers: Map<String, String> = emptyMap()
    ) {
        check(!released) { "MpvPlayerEngine ya fue liberado" }
        require(newUrl.isNotBlank()) { "La URL de reproducción está vacía" }

        if (!initialized) {
            play(newUrl, headers)
            if (!subtitleUrl.isNullOrBlank()) addExternalSubtitle(subtitleUrl)
            return
        }

        // 1. Detiene descarga, vacía caché y libera códecs sin destruir el SurfaceView
        mpvView.command("stop")

        // 2. Carga la nueva fuente limpia en cuanto libmpv termina de vaciar buffers
        mpvView.postDelayed({
            if (!released) {
                loadCleanStream(newUrl, subtitleUrl, headers)
            }
        }, 250L)
    }

    fun onMpvIdleEvent() {
        if (!isSwitchingSource || released) return
        val urlToPlay = pendingStreamUrl ?: return
        val subToPlay = pendingSubtitleUrl
        val headersToApply = pendingHeaders

        pendingStreamUrl = null
        pendingSubtitleUrl = null
        pendingHeaders = emptyMap()
        isSwitchingSource = false

        loadCleanStream(urlToPlay, subToPlay, headersToApply)
    }

    private fun loadCleanStream(
        url: String,
        subtitleUrl: String?,
        headers: Map<String, String>
    ) {
        mpvView.command("set", "aid", "auto")
        mpvView.command("set", "sid", "auto")

        if (headers.isNotEmpty()) {
            val formattedHeaders = headers.map { "${it.key}: ${it.value}" }.joinToString(",")
            mpvView.command("set", "http-header-fields", formattedHeaders)
        } else {
            mpvView.command("set", "http-header-fields", "")
        }

        mpvView.command("loadfile", url, "replace")

        if (!subtitleUrl.isNullOrBlank()) {
            addExternalSubtitle(subtitleUrl)
        }

        mpvView.setPaused(false)
    }
    // ---> FIN DEL BLOQUE <---
    
    fun pause() {
        if (!initialized || released) return
        mpvView.setPaused(true)
    }

    fun resume() {
        if (!initialized || released) return
        mpvView.setPaused(false)
    }

    fun togglePause() {
        if (!initialized || released) return
        mpvView.setPaused(!mpvView.isPaused())
    }

    fun isPaused(): Boolean {
        if (!initialized || released) return true
        return mpvView.isPaused()
    }

    fun seekTo(positionMs: Long) {
        if (!initialized || released) return
        mpvView.seekToMs(positionMs)
    }

    fun seekBy(deltaMs: Long): Long {
        val current = getCurrentPosition()
        val dur = getDuration()
        val target = if (dur > 0L) (current + deltaMs).coerceIn(0L, dur) else (current + deltaMs).coerceAtLeast(0L)
        seekTo(target)
        return target
    }

    fun getCurrentPosition(): Long = if (!initialized || released) 0L else mpvView.getPositionMs()
    fun getDuration(): Long = if (!initialized || released) 0L else mpvView.getDurationMs()

        fun getSpeed(): Float {
        if (!initialized || released) return 1.0f
        return (mpvView.getProp<Double>("speed") ?: 1.0).toFloat()
    }

    fun cycleResizeMode(): String {
        if (!initialized || released) return panNames[resizeIndex]
        resizeIndex = (resizeIndex + 1) % panNames.size
        when (resizeIndex) {
            0 -> { // Ajustar: sin recorte, conserva la proporción
                mpvView.command("set", "panscan", "0")
                mpvView.command("set", "keepaspect", "yes")
                mpvView.command("set", "video-aspect-override", "-1")
            }
            1 -> { // Estirar: llena la pantalla sin conservar la proporción
                mpvView.command("set", "panscan", "0")
                mpvView.command("set", "keepaspect", "no")
                mpvView.command("set", "video-aspect-override", "-1")
            }
            2 -> { // Zoom: llena recortando
                mpvView.command("set", "keepaspect", "yes")
                mpvView.command("set", "video-aspect-override", "-1")
                mpvView.command("set", "panscan", "1")
            }
        }
        return panNames[resizeIndex]
    }

    fun currentResizeName(): String = panNames[resizeIndex]

    fun setDrawerMode(open: Boolean) {
        if (!initialized || released) return
        if (open) {
            // Encoge el video al ~56% (2^-0.84) y lo alinea a la izquierda sin tocar el SurfaceView
            mpvView.command("set", "video-zoom", "-0.02")
            mpvView.command("set", "video-align-x", "-0.0")
            mpvView.command("set", "video-align-y", "0.0")
        } else {
            // Restaura pantalla completa centrada al instante
            mpvView.command("set", "video-zoom", "0.0")
            mpvView.command("set", "video-align-x", "0.0")
            mpvView.command("set", "video-align-y", "0.0")
        }
    }


    fun getTracks(): List<MpvTrack> {
        if (!initialized || released) return emptyList()
        val count = mpvView.getProp<Int>("track-list/count") ?: 0
        val list = mutableListOf<MpvTrack>()
        for (i in 0 until count) {
            val type = mpvView.getProp<String>("track-list/$i/type").orEmpty()
            val id = mpvView.getProp<Int>("track-list/$i/id") ?: continue
            val title = mpvView.getProp<String>("track-list/$i/title").orEmpty()
            val lang = mpvView.getProp<String>("track-list/$i/lang").orEmpty()
            val codec = mpvView.getProp<String>("track-list/$i/codec").orEmpty().uppercase()
            val selected = mpvView.getProp<Boolean>("track-list/$i/selected") ?: false
            list.add(MpvTrack(id, type, title, lang, codec, selected))
        }
        return list
    }

    fun selectAudioTrack(trackId: Int) {
        if (initialized && !released) mpvView.mpv.setPropertyInt("aid", trackId)
    }

    fun selectSubtitleTrack(trackId: Int?) {
        if (!initialized || released) return
        if (trackId == null) mpvView.command("set", "sid", "no")
        else mpvView.mpv.setPropertyInt("sid", trackId)
    }

    fun addExternalSubtitle(subUrl: String) {
        if (initialized && !released && subUrl.isNotBlank()) {
            mpvView.command("sub-add", subUrl, "select", "Externo")
        }
    }

    fun getVideoSummary(): String {
        if (!initialized || released) return "Auto"
        val w = mpvView.getProp<Int>("video-params/w") ?: 0
        val h = mpvView.getProp<Int>("video-params/h") ?: 0
        val fps = mpvView.getProp<Double>("container-fps") ?: 0.0
        val hwdec = mpvView.getProp<String>("hwdec-current").orEmpty()
        if (h <= 0) return "Auto"
        val fpsStr = if (fps > 0.0) " · ${String.format("%.2f", fps)} fps" else ""
        val hwStr = if (hwdec.isNotBlank() && hwdec != "no") " ($hwdec)" else ""
        return "${w}x${h}$fpsStr$hwStr"
    }

    fun droppedFrames(): Long {
        if (!initialized || released) return 0L
        return mpvView.getProp<Long>("frame-drop-count") ?: 0L
    }

    fun getAudioSummary(): String {
        val active = getTracks().firstOrNull { it.type == "audio" && it.selected } ?: return "Por defecto"
        val label = active.lang.uppercase().ifBlank { active.title.ifBlank { "Pista #${active.id}" } }
        return if (active.codec.isNotBlank()) "$label · ${active.codec}" else label
    }

    fun getSubtitleSummary(): String {
        val active = getTracks().firstOrNull { it.type == "sub" && it.selected } ?: return "Desactivados"
        return active.lang.uppercase().ifBlank { active.title.ifBlank { "Sub #${active.id}" } }
    }

    fun release() {
        if (released) return
        released = true
        if (initialized) {
            runCatching { mpvView.releasePlayer() }
        }
        container.removeView(mpvView)
        previousExoVisibility?.let { visibility ->
            exoPlayerView?.visibility = visibility
        }
        previousExoVisibility = null
        initialized = false
    }
}
