package com.streamnext.tv.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import android.view.animation.DecelerateInterpolator

class PlayerSettingsDrawer(
    private val context: Context,
    private val onClose: () -> Unit
) {
    data class SettingItem(
        val id: String,
        val icon: String,
        val title: String,
        val subtitle: String? = null,
        val hasSubmenu: Boolean = true,
        val onClick: () -> Unit
    )

    val container: LinearLayout
    private val headerTitle: TextView
    private val itemsContainer: LinearLayout

    var isOpen: Boolean = false
        private set

    init {
        container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121316"))
            setPadding(dp(24), dp(32), dp(28), dp(24))
            visibility = View.GONE
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }

        headerTitle = TextView(context).apply {
            text = "Configuración"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(4), 0, 0, dp(20))
        }
        container.addView(headerTitle)

        val scrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            clipChildren = false
        }

        itemsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipToPadding = false
            clipChildren = false
            // Este padding lateral deja espacio para que el zoom 1.02x nunca se corte
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        scrollView.addView(itemsContainer)
        container.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun show(title: String = "Configuración", items: List<SettingItem>, delayMs: Long = 0L, focusItemId: String? = null) {
        headerTitle.text = title
        itemsContainer.removeAllViews()

        val rowViews = mutableListOf<View>()
        items.forEachIndexed { index, item ->
            val row = createSettingCard(item)
            row.id = View.generateViewId()
            rowViews.add(row)
            itemsContainer.addView(row)
        }

        // Configurar navegación D-Pad
        for (i in rowViews.indices) {
            val current = rowViews[i]
            current.nextFocusUpId = if (i > 0) rowViews[i - 1].id else current.id
            current.nextFocusDownId = if (i < rowViews.size - 1) rowViews[i + 1].id else current.id
            current.nextFocusLeftId = current.id
            current.nextFocusRightId = current.id
        }

        isOpen = true
        container.visibility = View.VISIBLE
        rowViews.firstOrNull()?.requestFocus()
    }

    fun hide() {
        if (isOpen) {
            isOpen = false
            container.visibility = View.GONE
            onClose()
        }
    }

    private fun createSettingCard(item: SettingItem): LinearLayout {
        val iconView = TextView(context).apply {
            text = item.icon
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(32), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(14)
            }
        }

        val titleView = TextView(context).apply {
            text = item.title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        val subtitleView = TextView(context).apply {
            text = item.subtitle ?: ""
            setTextColor(Color.parseColor("#99FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = if (item.subtitle.isNullOrBlank()) View.GONE else View.VISIBLE
        }

        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleView)
            addView(subtitleView)
        }

        val arrowView = TextView(context).apply {
            text = if (item.hasSubmenu) "›" else ""
            setTextColor(Color.parseColor("#99FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(dp(8), 0, 0, 0)
        }

        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isFocusable = true
            isFocusableInTouchMode = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(12)
            }

            addView(iconView)
            addView(textColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(arrowView)

            applyCardStyle(this, iconView, titleView, subtitleView, arrowView, false)

            setOnFocusChangeListener { _, hasFocus ->
                applyCardStyle(this, iconView, titleView, subtitleView, arrowView, hasFocus)
                animate().scaleX(if (hasFocus) 1.02f else 1.0f)
                    .scaleY(if (hasFocus) 1.02f else 1.0f)
                    .setDuration(100)
                    .start()
            }

            setOnClickListener { item.onClick() }

            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN &&
                    (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_BACK)
                ) {
                    hide()
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun applyCardStyle(
        card: LinearLayout,
        icon: TextView,
        title: TextView,
        subtitle: TextView,
        arrow: TextView,
        focused: Boolean
    ) {
        card.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(if (focused) Color.WHITE else Color.parseColor("#1A1F26"))
        }
        val primaryColor = if (focused) Color.BLACK else Color.WHITE
        val secondaryColor = if (focused) Color.parseColor("#B3000000") else Color.parseColor("#99FFFFFF")

        icon.setTextColor(primaryColor)
        title.setTextColor(primaryColor)
        subtitle.setTextColor(secondaryColor)
        arrow.setTextColor(secondaryColor)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()
}
