package com.streamnext.tv.ui

import android.content.Context
import android.util.AttributeSet
import `is`.xyz.mpv.BaseMPVView
import `is`.xyz.mpv.MPV

class MpvPlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : BaseMPVView(context, attrs) {

    override fun initOptions() {
        // Decodificación por hardware segura en Chromecast / Android TV
        MPV.setOptionString("hwdec", "mediacodec-copy")
        MPV.setOptionString("vo", "gpu")
        MPV.setOptionString("gpu-context", "android")
        MPV.setOptionString("opengl-es", "yes")

        // Caché en RAM (evita saturar el disco lento eMMC del Chromecast)
        MPV.setOptionString("cache", "yes")
        MPV.setOptionString("demuxer-max-bytes", "45MiB")
        MPV.setOptionString("demuxer-max-back-bytes", "15MiB")

        // Sincronización A/V suave
        MPV.setOptionString("video-sync", "audio")
        MPV.setOptionString("hr-seek", "yes")

        // Red y reconexión para enlaces HTTP/Debrid
        MPV.setOptionString("user-agent", PlayerNetwork.DEFAULT_USER_AGENT)
        MPV.setOptionString("tls-verify", "no")
        MPV.setOptionString("network-timeout", "20")
    }

    override fun postInitOptions() {
        MPV.setOptionString("sub-auto", "fuzzy")
        MPV.setOptionString("alang", "es,spa,lat,en,eng")
        MPV.setOptionString("slang", "es,spa,lat")
        MPV.setOptionString("keep-open", "yes")
    }

    override fun observeProperties() {
        MPV.observeProperty("time-pos", MPV.mpvFormat.MPV_FORMAT_DOUBLE)
        MPV.observeProperty("duration", MPV.mpvFormat.MPV_FORMAT_DOUBLE)
        MPV.observeProperty("pause", MPV.mpvFormat.MPV_FORMAT_FLAG)
        MPV.observeProperty("eof-reached", MPV.mpvFormat.MPV_FORMAT_FLAG)
    }

    fun playStream(url: String, headers: Map<String, String> = emptyMap()) {
        if (headers.isNotEmpty()) {
            val headerList = headers.entries.joinToString(",") { "${it.key}: ${it.value}" }
            MPV.setOptionString("http-header-fields", headerList)
        }
        playFile(url)
    }

    fun setPaused(paused: Boolean) {
        MPV.setPropertyBoolean("pause", paused)
    }

    fun isPaused(): Boolean = MPV.getPropertyBoolean("pause") ?: false

    fun seekToMs(positionMs: Long) {
        val seconds = (positionMs / 1000.0).coerceAtLeast(0.0)
        MPV.command(arrayOf("seek", seconds.toString(), "absolute"))
    }

    fun getPositionMs(): Long {
        val posSec = MPV.getPropertyDouble("time-pos") ?: 0.0
        return (posSec * 1000.0).toLong()
    }

    fun getDurationMs(): Long {
        val durSec = MPV.getPropertyDouble("duration") ?: 0.0
        return (durSec * 1000.0).toLong()
    }

    fun releasePlayer() {
        runCatching {
            MPV.command(arrayOf("stop"))
            destroy()
        }
    }
}
