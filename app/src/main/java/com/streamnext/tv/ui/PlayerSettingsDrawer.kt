package com.streamnext.tv.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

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

    // Vídeo que se encoge al abrir. Se asigna con attachVideo().
    private var videoHost: View? = null

    // true en ExoPlayer; en MPV conviene false hasta que la superficie esté estable
    var scaleVideo: Boolean = true

    // Tiempos y curvas: ajustables sin tocar la lógica
    private val panelMs = 260L
    private val videoMs = 260L
    private val videoDelayMs = 0L
    private val shrinkTo = 0.5875f        // 1128 / 1920
    private val shrinkLeftFrac = 0.0292f  // 56 / 1920
    private val openCurve = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val closeCurve = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    private var panelAnimator: ValueAnimator? = null
    private var videoAnimator: ValueAnimator? = null
    private var cardHost: View? = null
    private var cardAnimator: ValueAnimator? = null
    private val cardScaleY = 0.8667f   // 936 / 1080
    private val cardTopFrac = 0.0667f  // 72 / 1080

    fun attachCard(view: View) {
        cardHost = view
    }

    init {
        container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111216"))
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
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        scrollView.addView(itemsContainer)
        container.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun attachVideo(view: View) {
        videoHost = view
    }

    fun show(
        title: String = "Configuración",
        items: List<SettingItem>,
        delayMs: Long = 0L,
        focusItemId: String? = null
    ) {
        headerTitle.text = title
        itemsContainer.removeAllViews()

        val rowViews = mutableListOf<View>()
        items.forEach { item ->
            val row = createSettingCard(item)
            row.id = View.generateViewId()
            rowViews.add(row)
            itemsContainer.addView(row)
        }

        for (i in rowViews.indices) {
            val current = rowViews[i]
            current.nextFocusUpId = if (i > 0) rowViews[i - 1].id else current.id
            current.nextFocusDownId = if (i < rowViews.size - 1) rowViews[i + 1].id else current.id
            current.nextFocusLeftId = current.id
            current.nextFocusRightId = current.id
        }

        val wasOpen = isOpen
        isOpen = true
        if (wasOpen) {
            // Solo cambia el contenido: no se vuelve a animar
            rowViews.firstOrNull()?.requestFocus()
        } else {
            animateDrawer(true, delayMs) {
                rowViews.firstOrNull()?.requestFocus()
            }
        }
    }

    fun hide() {
        if (!isOpen) return
        isOpen = false
        animateDrawer(false) { onClose() }
    }

    private fun animateDrawer(open: Boolean, startDelayMs: Long = 0L, onEnd: () -> Unit = {}) {
        val video = if (scaleVideo) videoHost else null
        val panelW = (container.layoutParams?.width ?: 0).takeIf { it > 0 }
            ?: (context.resources.displayMetrics.widthPixels * 0.38f).toInt()
        val panelWf = panelW.toFloat()

        panelAnimator?.cancel()
        videoAnimator?.cancel()

        if (open) {
            // Primero la posición fuera de pantalla, luego visible: nunca aparece en el sitio
            container.alpha = 1f
            container.translationX = panelWf
            container.visibility = View.VISIBLE
        }

        val panelFrom = container.translationX
        val panelTo = if (open) 0f else panelWf
        val curve = if (open) openCurve else closeCurve

        panelAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = panelMs
            startDelay = if (open) startDelayMs else 0L
            interpolator = curve
            addUpdateListener { va ->
                container.translationX = panelFrom + (panelTo - panelFrom) * va.animatedFraction
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!open) container.visibility = View.GONE
                    onEnd()
                }
            })
            start()
        }

        if (video != null) {
            val videoFrom = video.scaleX
            val videoTo = if (open) shrinkTo else 1f
            video.pivotX = 0f
            video.pivotY = video.height / 2f
            videoAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = videoMs
                startDelay = if (open) startDelayMs + videoDelayMs else videoDelayMs
                interpolator = curve
                addUpdateListener { va ->
                    val s = videoFrom + (videoTo - videoFrom) * va.animatedFraction
                    video.scaleX = s
                    video.scaleY = s
                }
                start()
            }
        }

        cardHost?.let { card ->
            val parent = card.parent as? View
            val pw = parent?.width?.toFloat() ?: 0f
            val ph = parent?.height?.toFloat() ?: 0f
            val fromSx = card.scaleX
            val toSx = if (open) shrinkTo else 1f
            val fromSy = card.scaleY
            val toSy = if (open) cardScaleY else 1f
            val fromTx = card.translationX
            val toTx = if (open) pw * shrinkLeftFrac else 0f
            val fromTy = card.translationY
            val toTy = if (open) ph * cardTopFrac else 0f
            card.pivotX = 0f
            card.pivotY = 0f
            cardAnimator?.cancel()
            cardAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = videoMs
                startDelay = if (open) startDelayMs + videoDelayMs else videoDelayMs
                interpolator = curve
                addUpdateListener { va ->
                    val f = va.animatedFraction
                    card.scaleX = fromSx + (toSx - fromSx) * f
                    card.scaleY = fromSy + (toSy - fromSy) * f
                    card.translationX = fromTx + (toTx - fromTx) * f
                    card.translationY = fromTy + (toTy - fromTy) * f
                }
                start()
            }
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
