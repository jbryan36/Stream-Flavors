package com.streamnext.tv.ui

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.view.Display
import androidx.annotation.WorkerThread
import androidx.media3.common.Format
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import okhttp3.Request
import java.io.IOException
import com.streamnext.tv.ui.PlayerNetwork

object MatroskaHeader {
    private const val HEADER_BYTES = 1024 * 1024
    private const val TIMEOUT_MS = 6000

    private const val ID_EBML = 0x1A45DFA3
    private const val ID_SEGMENT = 0x18538067
    private const val ID_TRACKS = 0x1654AE6B
    private const val ID_TRACK_ENTRY = 0xAE
    private const val ID_TRACK_TYPE = 0x83
    private const val ID_DEFAULT_DURATION = 0x23E383
    private const val ID_CLUSTER = 0x1F43B675
    private const val TRACK_TYPE_VIDEO = 1

    @WorkerThread
    fun readFrameRate(uri: Uri): Float = readFrameRate(uri, emptyMap())

    @WorkerThread
    fun readFrameRate(uri: Uri, headers: Map<String, String> = emptyMap()): Float {
        val header = try {
            download(uri, headers)
        } catch (e: IOException) {
            return Format.NO_VALUE.toFloat()
        }
        return try {
            parseFrameRate(header)
        } catch (e: RuntimeException) {
            Format.NO_VALUE.toFloat()
        }
    }

    private fun download(uri: Uri, headers: Map<String, String>): ByteArray {
        val requestBuilder = Request.Builder()
            .url(uri.toString())
            .header("Range", "bytes=0-${HEADER_BYTES - 1}")

        if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            requestBuilder.header("User-Agent", PlayerNetwork.DEFAULT_USER_AGENT)
        }
        headers.forEach { (key, value) -> requestBuilder.header(key, value) }

        PlayerNetwork.client.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) return ByteArray(0)
            val body = response.body ?: return ByteArray(0)
            val buffer = ByteArray(HEADER_BYTES)
            var filled = 0
            body.byteStream().use { input ->
                while (filled < buffer.size) {
                    val read = input.read(buffer, filled, buffer.size - filled)
                    if (read == -1) break
                    filled += read
                }
            }
            return buffer.copyOf(filled)
        }
    }

    fun parseFrameRate(data: ByteArray): Float {
        if (data.isEmpty()) return Format.NO_VALUE.toFloat()
        val pos = intArrayOf(0)
        if (readId(data, pos) != ID_EBML) return Format.NO_VALUE.toFloat()
        pos[0] = skip(data, pos)
        if (readId(data, pos) != ID_SEGMENT) return Format.NO_VALUE.toFloat()
        val segmentSize = readSize(data, pos)
        val segmentEnd = if (segmentSize < 0) data.size else min(data.size.toLong(), pos[0] + segmentSize).toInt()
        while (pos[0] < segmentEnd) {
            val id = readId(data, pos)
            val size = readSize(data, pos)
            if (id == ID_CLUSTER || size < 0) break
            val end = min(segmentEnd.toLong(), pos[0] + size).toInt()
            if (id == ID_TRACKS) {
                return parseTracks(data, pos[0], end)
            }
            pos[0] = end
        }
        return Format.NO_VALUE.toFloat()
    }

    private fun parseTracks(data: ByteArray, start: Int, end: Int): Float {
        val pos = intArrayOf(start)
        while (pos[0] < end) {
            val id = readId(data, pos)
            val size = readSize(data, pos)
            if (size < 0) break
            val entryEnd = min(end.toLong(), pos[0] + size).toInt()
            if (id == ID_TRACK_ENTRY) {
                var type = 0L
                var defaultDuration = 0L
                val child = intArrayOf(pos[0])
                while (child[0] < entryEnd) {
                    val childId = readId(data, child)
                    val childSize = readSize(data, child)
                    if (childSize < 0) break
                    if (childId == ID_TRACK_TYPE) {
                        type = readUnsigned(data, child[0], childSize.toInt())
                    } else if (childId == ID_DEFAULT_DURATION) {
                        defaultDuration = readUnsigned(data, child[0], childSize.toInt())
                    }
                    child[0] += childSize.toInt()
                }
                if (type == TRACK_TYPE_VIDEO.toLong() && defaultDuration > 0L) {
                    return 1_000_000_000f / defaultDuration
                }
            }
            pos[0] = entryEnd
        }
        return Format.NO_VALUE.toFloat()
    }

    private fun readId(data: ByteArray, pos: IntArray): Int {
        if (pos[0] >= data.size) throw IllegalStateException("eof")
        val first = data[pos[0]].toInt() and 0xFF
        val length = Integer.numberOfLeadingZeros(first) - 24 + 1
        if (length < 1 || length > 4 || pos[0] + length > data.size) throw IllegalStateException("bad id")
        var id = 0
        for (i in 0 until length) {
            id = (id shl 8) or (data[pos[0] + i].toInt() and 0xFF)
        }
        pos[0] += length
        return id
    }

    private fun readSize(data: ByteArray, pos: IntArray): Long {
        if (pos[0] >= data.size) throw IllegalStateException("eof")
        val first = data[pos[0]].toInt() and 0xFF
        val length = Integer.numberOfLeadingZeros(first) - 24 + 1
        if (length < 1 || length > 8 || pos[0] + length > data.size) throw IllegalStateException("bad size")
        var value = (first and (0xFF shr length)).toLong()
        var allOnes = value == (0xFF shr length).toLong()
        for (i in 1 until length) {
            val b = data[pos[0] + i].toInt() and 0xFF
            value = (value shl 8) or b.toLong()
            allOnes = allOnes and (b == 0xFF)
        }
        pos[0] += length
        return if (allOnes) -1L else value
    }

    private fun skip(data: ByteArray, pos: IntArray): Int {
        val size = readSize(data, pos)
        if (size < 0) throw IllegalStateException("unknown size")
        return (pos[0] + size).toInt()
    }

    private fun readUnsigned(data: ByteArray, start: Int, length: Int): Long {
        var value = 0L
        for (i in 0 until length) {
            value = (value shl 8) or (data[start + i].toInt() and 0xFF).toLong()
        }
        return value
    }

    fun normalizeFrameRate(fps: Float): Float {
        return when {
            abs(fps - 23.976f) < 0.05f -> 23.976f
            abs(fps - 24.0f) < 0.05f -> 24.0f
            abs(fps - 25.0f) < 0.05f -> 25.0f
            abs(fps - 29.97f) < 0.05f -> 29.97f
            abs(fps - 30.0f) < 0.05f -> 30.0f
            abs(fps - 50.0f) < 0.05f -> 50.0f
            abs(fps - 59.94f) < 0.05f -> 59.94f
            abs(fps - 60.0f) < 0.05f -> 60.0f
            else -> fps
        }
    }

    fun applyFrameRateMode(activity: Activity, targetFps: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || targetFps <= 0f) return false
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay
        } ?: return false

        val currentMode = display.mode
        var bestMode: Display.Mode? = null
        var bestDiff = Float.MAX_VALUE

        for (mode in display.supportedModes) {
            if (mode.physicalWidth != currentMode.physicalWidth || mode.physicalHeight != currentMode.physicalHeight) {
                continue
            }
            val refresh = mode.refreshRate
            val multiple = (refresh / targetFps).roundToInt()
            if (multiple >= 1) {
                val diff = abs(refresh - multiple * targetFps)
                if (diff < 0.1f && diff < bestDiff) {
                    bestDiff = diff
                    bestMode = mode
                }
            }
        }

        if (bestMode != null && bestMode.modeId != currentMode.modeId) {
            val params = activity.window.attributes
            params.preferredDisplayModeId = bestMode.modeId
            activity.window.attributes = params
            return true
        }
        return false
    }
}
