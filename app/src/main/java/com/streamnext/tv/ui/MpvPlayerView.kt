package com.streamnext.tv.ui

import android.content.Context
import android.util.AttributeSet
import `is`.xyz.mpv.BaseMPVView
import `is`.xyz.mpv.MPVLib

class MpvPlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : BaseMPVView(context, attrs) {

    override fun initOptions() {
        // Decodificación por hardware segura en Chromecast / Android TV
        MPVLib.setOptionString("hwdec", "mediacodec-copy")
        MPVLib.setOptionString("vo", "gpu")
        MPVLib.setOptionString("gpu-context", "android")
        MPVLib.setOptionString("opengl-es", "yes")

        // Caché en RAM (evita saturar el disco lento eMMC del Chromecast)
        MPVLib.setOptionString("cache", "yes")
        MPVLib.setOptionString("demuxer-max-bytes", "45MiB")
        MPVLib.setOptionString("demuxer-max-back-bytes", "15MiB")

        // Sincronización A/V suave
        MPVLib.setOptionString("video-sync", "audio")
        MPVLib.setOptionString("hr-seek", "yes")

        // Red y reconexión para enlaces HTTP/Debrid
        MPVLib.setOptionString("user-agent", PlayerNetwork.DEFAULT_USER_AGENT)
        MPVLib.setOptionString("tls-verify", "no")
        MPVLib.setOptionString("network-timeout", "20")
    }

    override fun postInitOptions() {
        MPVLib.setOptionString("sub-auto", "fuzzy")
        MPVLib.setOptionString("alang", "es,spa,lat,en,eng")
        MPVLib.setOptionString("slang", "es,spa,lat")
        MPVLib.setOptionString("keep-open", "yes")
    }

    override fun observeProperties() {
        MPVLib.observeProperty("time-pos", MPVLib.mpvFormat.MPV_FORMAT_DOUBLE)
        MPVLib.observeProperty("duration", MPVLib.mpvFormat.MPV_FORMAT_DOUBLE)
        MPVLib.observeProperty("pause", MPVLib.mpvFormat.MPV_FORMAT_FLAG)
        MPVLib.observeProperty("eof-reached", MPVLib.mpvFormat.MPV_FORMAT_FLAG)
    }

    fun playStream(url: String, headers: Map<String, String> = emptyMap()) {
        if (headers.isNotEmpty()) {
            val headerList = headers.entries.joinToString(",") { "${it.key}: ${it.value}" }
            MPVLib.setOptionString("http-header-fields", headerList)
        }
        playFile(url)
    }

    fun setPaused(paused: Boolean) {
        MPVLib.setPropertyBoolean("pause", paused)
    }

    fun isPaused(): Boolean = MPVLib.getPropertyBoolean("pause") ?: false

    fun seekToMs(positionMs: Long) {
        val seconds = (positionMs / 1000.0).coerceAtLeast(0.0)
        MPVLib.command(arrayOf("seek", seconds.toString(), "absolute"))
    }

    fun getPositionMs(): Long {
        val posSec = MPVLib.getPropertyDouble("time-pos") ?: 0.0
        return (posSec * 1000.0).toLong()
    }

    fun getDurationMs(): Long {
        val durSec = MPVLib.getPropertyDouble("duration") ?: 0.0
        return (durSec * 1000.0).toLong()
    }

    fun releasePlayer() {
        runCatching {
            MPVLib.command(arrayOf("stop"))
            destroy()
        }
    }
}
