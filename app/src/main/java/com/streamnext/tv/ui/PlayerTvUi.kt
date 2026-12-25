package com.streamnext.tv.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import java.util.Date
import java.util.Locale

@OptIn(UnstableApi::class)
class PlayerTvUi(private val context: Context) {

    val bottomContainer: LinearLayout
    val badgeRow: LinearLayout
    val titleText: TextView
    val episodeText: TextView
    val seekBar: SeekBar
    val timeElapsedText: TextView
    val timeRemainingText: TextView
    val btnSkip85: Button
    val btnSettings: Button
    val floatingSkipButton: TextView
    val osdToastText: TextView

    var isVisible: Boolean = false
        private set

    private var isScrubbing = false

    init {
        val gradient = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(
                Color.parseColor("#F0080B10"),
                Color.parseColor("#CC080B10"),
                Color.parseColor("#00080B10")
            )
        )

        bottomContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = gradient
            setPadding(dp(48), dp(40), dp(48), dp(32))
            visibility = View.GONE
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            clipChildren = false
            clipToPadding = false  
        }

        badgeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        bottomContainer.addView(badgeRow)

        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, 0, 0, dp(14))
        }

        titleText = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleRow.addView(titleText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        episodeText = TextView(context).apply {
            setTextColor(Color.parseColor("#B3FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14), 0, 0, dp(2))
            visibility = View.GONE
        }
        titleRow.addView(episodeText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottomContainer.addView(titleRow)

        seekBar = SeekBar(context).apply {
            id = View.generateViewId()
            max = 1000
            isFocusable = true
            isFocusableInTouchMode = false
            setPadding(0, dp(8), 0, dp(8))
            clipChildren = false
            clipToPadding = false  
            progressDrawable.setTint(Color.WHITE)
            thumb?.setTint(Color.WHITE)
        }
        bottomContainer.addView(seekBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val footerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(8), 0, 0)
        }

        timeElapsedText = TextView(context).apply {
            text = "00:00"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        footerRow.addView(timeElapsedText)

        timeRemainingText = TextView(context).apply {
            text = ""
            setTextColor(Color.parseColor("#CCFFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(20), 0, 0, 0)
        }
        footerRow.addView(timeRemainingText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        btnSkip85 = createTvPillButton("▶\uFE0E|  Saltar Intro")
        btnSettings = createTvPillButton("⚙\uFE0E  Configuración")

        val buttons = listOf(btnSkip85, btnSettings)
        for (i in buttons.indices) {
            val btn = buttons[i]
            val prev = buttons[(i - 1 + buttons.size) % buttons.size]
            val next = buttons[(i + 1) % buttons.size]
            btn.nextFocusLeftId = prev.id
            btn.nextFocusRightId = next.id
            btn.nextFocusUpId = seekBar.id
            footerRow.addView(btn)
        }

        seekBar.nextFocusDownId = btnSettings.id
        bottomContainer.addView(footerRow)

        floatingSkipButton = TextView(context).apply {
            text = "▶\uFE0E|  Saltar Intro"
            setTextColor(Color.parseColor("#F5FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(22), dp(11), dp(22), dp(11))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor("#D9161B24"))
                setStroke(dp(2), Color.parseColor("#99FFFFFF"))
            }
            visibility = View.GONE
            isFocusable = true
        }

        osdToastText = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(14), dp(24), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#CC0D1117"))
                setStroke(dp(1), Color.parseColor("#4DFFFFFF"))
            }
            visibility = View.GONE
        }
    }

    fun attachToRoot(root: FrameLayout) {
        root.clipChildren = false
        root.clipToPadding = false
        root.addView(
            bottomContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
        root.addView(
            floatingSkipButton,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                setMargins(0, 0, dp(48), dp(54))
            }
        )
        root.addView(
            osdToastText,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
    }

    fun showControls(focusSeekBar: Boolean = true) {
        if (!isVisible) {
            isVisible = true
            bottomContainer.alpha = 0f
            bottomContainer.visibility = View.VISIBLE
            bottomContainer.animate().alpha(1f).setDuration(180).start()
        }
        if (focusSeekBar && bottomContainer.findFocus() == null) {
            seekBar.requestFocus()
        }
    }

    fun hideControls() {
        if (isVisible) {
            isVisible = false
            bottomContainer.visibility = View.GONE
        }
    }

    fun showOsd(message: String) {
        osdToastText.text = message
        osdToastText.visibility = View.VISIBLE
    }

    fun hideOsd() {
        osdToastText.visibility = View.GONE
    }

    fun updateTitle(identity: MediaIdentity?, fallbackTitle: String?) {
        if (identity != null && !identity.name.isNullOrBlank()) {
            titleText.text = identity.name
            if (identity.isEpisode()) {
                episodeText.text = "S${identity.season} · E${identity.episode}"
                episodeText.visibility = View.VISIBLE
            } else {
                episodeText.visibility = View.GONE
            }
        } else {
            titleText.text = fallbackTitle?.takeIf { it.isNotBlank() } ?: "Reproduciendo"
            episodeText.visibility = View.GONE
        }
    }

    fun updateBadges(video: Format?, audio: Format?) {
        badgeRow.removeAllViews()
        val badges = mutableListOf<String>()

        var dynamicRange: String? = null
        if (video != null) {
            if (video.width >= 3200 || video.height >= 2000) badges.add("4K")
            else if (video.width >= 1800 || video.height >= 1000) badges.add("1080p")
            else if (video.width >= 1200 || video.height >= 700) badges.add("720p")

            dynamicRange = detectDynamicRange(video)
        }

        var audioBadge: String? = null
        if (audio != null) {
            if (BestAudioTrackSelector.isObjectAudio(audio)) {
                audioBadge = if (BestAudioTrackSelector.describeCodec(audio).contains("DTS:X")) "DTS:X" else "DOLBY ATMOS"
            } else if (audio.channelCount >= 6) {
                audioBadge = if (audio.channelCount >= 8) "7.1" else "5.1"
            }
        }

        if (dynamicRange == "DOLBY VISION" && audioBadge == "DOLBY ATMOS") {
            badges.add("DOLBY VISION · ATMOS")
            audioBadge = null
        } else if (dynamicRange != null && dynamicRange != "SDR") {
            badges.add(dynamicRange)
        }

        if (audioBadge != null) {
            badges.add(audioBadge)
        }

        for (label in badges) {
            val tv = TextView(context).apply {
                text = label
                setTextColor(Color.parseColor("#E6FFFFFF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                letterSpacing = 0.08f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(Color.parseColor("#33FFFFFF"))
                    setStroke(dp(1), Color.parseColor("#4DFFFFFF"))
                }
            }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
            badgeRow.addView(tv, lp)
        }
    }

    fun updateTimes(positionMs: Long, durationMs: Long, speed: Float = 1f) {
        if (durationMs <= 0L) {
            timeElapsedText.text = formatMillis(positionMs)
            timeRemainingText.text = ""
            return
        }

        timeElapsedText.text = formatMillis(positionMs)
        if (!isScrubbing) {
            seekBar.progress = ((positionMs * 1000L) / durationMs).toInt().coerceIn(0, 1000)
        }

        val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
        val endsAt = System.currentTimeMillis() + (remainingMs / (if (speed > 0f) speed else 1f)).toLong()
        val timeFormat = DateFormat.getTimeFormat(context)
        val endClock = timeFormat.format(Date(endsAt))

        val sb = SpannableStringBuilder()
        if (remainingMs > 0L) {
            val endLabel = "Termina a las $endClock"
            sb.append(endLabel)
            sb.setSpan(ForegroundColorSpan(Color.parseColor("#99FFFFFF")), 0, endLabel.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append("    ")
        }
        sb.append("-").append(formatMillis(remainingMs))
        timeRemainingText.text = sb
    }

    fun setScrubbingState(scrubbing: Boolean) {
        isScrubbing = scrubbing
    }

    private fun createTvPillButton(label: String): Button {
        return Button(context).apply {
            id = View.generateViewId()
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(12), dp(5), dp(12), dp(5))
            isFocusable = true
            isFocusableInTouchMode = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(10)
            }
            applyPillStyle(this, false)
            setOnFocusChangeListener { v, hasFocus ->
                applyPillStyle(v as Button, hasFocus)
                v.animate().scaleX(if (hasFocus) 1.06f else 1.0f)
                    .scaleY(if (hasFocus) 1.06f else 1.0f)
                    .setDuration(110)
                    .start()
            }
        }
    }

    private fun applyPillStyle(button: Button, focused: Boolean) {
        button.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(if (focused) Color.WHITE else Color.parseColor("#26FFFFFF"))
            setStroke(dp(if (focused) 2 else 1), if (focused) Color.WHITE else Color.parseColor("#4DFFFFFF"))
        }
        button.setTextColor(if (focused) Color.BLACK else Color.WHITE)
    }

    private fun detectDynamicRange(format: Format): String {
        val codecs = format.codecs ?: ""
        val mime = format.sampleMimeType ?: ""
        return when {
            MimeTypes.VIDEO_DOLBY_VISION == mime || codecs.startsWith("dvhe") || codecs.startsWith("dvh1") || codecs.startsWith("dav1") -> "DOLBY VISION"
            format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10"
            format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
            else -> "SDR"
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    companion object {
        fun formatMillis(ms: Long): String {
            val totalSeconds = (ms.coerceAtLeast(0L)) / 1000L
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return if (hours > 0) {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            }
        }
    }
}
