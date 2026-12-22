package com.streamnext.tv.ui

import android.content.Context

class TrackMemory(context: Context) {
    private val prefs = context.getSharedPreferences("streamnext_memory", Context.MODE_PRIVATE)

    fun saveProgress(mediaKey: String, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0L) return
        val ratio = positionMs.toFloat() / durationMs.toFloat()
        prefs.edit().apply {
            when {
                ratio >= 0.92f -> remove("prog_$mediaKey")
                positionMs > 15_000L -> putLong("prog_$mediaKey", positionMs)
            }
            apply()
        }
    }

    fun getProgress(mediaKey: String): Long {
        return prefs.getLong("prog_$mediaKey", 0L)
    }

    fun rememberAudio(showKey: String, language: String?) {
        if (language.isNullOrBlank()) return
        prefs.edit().putString("aud_$showKey", language).apply()
    }

    fun getRememberedAudio(showKey: String): String? {
        return prefs.getString("aud_$showKey", null)
    }

    fun rememberSubtitle(showKey: String, language: String?, disabled: Boolean) {
        prefs.edit().apply {
            if (disabled) {
                putString("sub_$showKey", "#off")
                putString("sub_global", "#off")
            } else if (!language.isNullOrBlank()) {
                putString("sub_$showKey", language)
                putString("sub_global", language)
            }
            apply()
        }
    }

    fun getRememberedSubtitle(showKey: String): String? {
        return prefs.getString("sub_$showKey", null) ?: prefs.getString("sub_global", null)
    }
}
