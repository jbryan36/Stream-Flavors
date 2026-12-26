package com.streamnext.tv.ui

import android.content.Context
import android.util.AttributeSet
import dev.jdtech.mpv.BaseMPVView
import dev.jdtech.mpv.MPV

class MpvPlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : BaseMPVView(context, attrs) {

    // Exponemos la instancia MPV interna para controlar pause, seek, pistas y progreso
    val engine: MPV
        get() = mpv

    override fun initOptions() {
        // Decodificación por hardware segura en Chromecast / Android TV
        mpv.setOptionString("hwdec", "mediacodec-copy")
        mpv.setOptionString("vo", "gpu")
        mpv.setOptionString("gpu-context", "android")
        mpv.setOptionString("opengl-es", "yes")

        // Caché en RAM (evita saturar el disco lento eMMC del Chromecast)
        mpv.setOptionString("cache", "yes")
        mpv.setOptionString("demuxer-max-bytes", "45MiB")
        mpv.setOptionString("demuxer-max-back-bytes", "15MiB")

        // Sincronización A/V suave para evitar tirones de video
        mpv.setOptionString("video-sync", "audio")
        mpv.setOptionString("hr-seek", "yes")

        // Red y reconexión para enlaces HTTP/Debrid
        mpv.setOptionString("user-agent", PlayerNetwork.DEFAULT_USER_AGENT)
        mpv.setOptionString("tls-verify", "no")
        mpv.setOptionString("network-timeout", "20")
    }

    override fun postInitOptions() {
        mpv.setOptionString("sub-auto", "fuzzy")
        mpv.setOptionString("alang", "es,spa,lat,en,eng")
        mpv.setOptionString("slang", "es,spa,lat")
        mpv.setOptionString("keep-open", "yes")
    }

    fun playStream(url: String, headers: Map<String, String> = emptyMap()) {
        if (headers.isNotEmpty()) {
            val headerList = headers.entries.joinToString(",") { "${it.key}: ${it.value}" }
            mpv.setOptionString("http-header-fields", headerList)
        }
        playFile(url)
    }

    fun setPaused(paused: Boolean) {
        mpv.prop["pause"] = paused
    }

    fun isPaused(): Boolean = mpv.prop["pause"] ?: false

    fun seekToMs(positionMs: Long) {
        val seconds = (positionMs / 1000.0).coerceAtLeast(0.0)
        mpv.command("seek", seconds.toString(), "absolute")
    }

    fun getPositionMs(): Long {
        val posSec: Double = mpv.prop["time-pos"] ?: 0.0
        return (posSec * 1000.0).toLong()
    }

    fun getDurationMs(): Long {
        val durSec: Double = mpv.prop["duration"] ?: 0.0
        return (durSec * 1000.0).toLong()
    }

    fun releasePlayer() {
        runCatching {
            mpv.command("stop")
            mpv.destroy()
        }
    }
}
