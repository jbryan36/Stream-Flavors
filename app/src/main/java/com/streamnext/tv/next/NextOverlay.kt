package com.streamnext.tv.next

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

data class NextItem(
    val id: String,
    val badge: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val isCurrent: Boolean = false,
    val payload: Any? = null
)

class NextOverlay(
    private val rootContainer: ViewGroup,
    private val onLoadImage: ((ImageView, String?) -> Unit)? = null,
    private val onLaunchStremioLink: (String) -> Unit,
    private val onVisibilityChanged: ((Boolean) -> Unit)? = null
) {
    private val context: Context = rootContainer.context
    private val engine = NextEngine(context)

    private val overlayContainer: FrameLayout
    private val headerTitle: TextView
    private val horizontalScroll: HorizontalScrollView
    private val cardsRow: LinearLayout

    private var items: List<NextItem> = emptyList()
    private var previousFocusView: View? = null

    val isVisible: Boolean
        get() = overlayContainer.visibility == View.VISIBLE

    init {
        overlayContainer = FrameLayout(context).apply {
            visibility = View.GONE
            alpha = 0f
            isClickable = true
            isFocusable = false
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(
                    Color.parseColor("#F2121824"),
                    Color.parseColor("#CC121824"),
                    Color.TRANSPARENT
                )
            )
            elevation = dp(24).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(290)
            ).apply {
                gravity = Gravity.BOTTOM
            }
        }

        val contentColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(24), dp(48), dp(28))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        headerTitle = TextView(context).apply {
            text = "A continuación"
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(4), 0, 0, dp(14))
        }

        horizontalScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        cardsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(24), dp(8))
        }

        horizontalScroll.addView(cardsRow)
        contentColumn.addView(headerTitle)
        contentColumn.addView(horizontalScroll)
        overlayContainer.addView(contentColumn)
        rootContainer.addView(overlayContainer)
    }

    /**
     * Único punto de entrada desde el player: carga episodios o secuelas en segundo plano
     */
    fun bindMedia(
        imdbId: String,
        mediaType: String,
        rawTitle: String,
        season: Int = 1,
        currentEpisode: Int = 1
    ) {
        engine.loadForPlayback(imdbId, mediaType, rawTitle, season, currentEpisode) { header, list ->
            headerTitle.text = header
            setItems(list)
        }
    }

    fun show() {
        if (isVisible) return

        previousFocusView = rootContainer.findFocus()
        overlayContainer.visibility = View.VISIBLE
        overlayContainer.animate().alpha(1f).setDuration(180).start()
        onVisibilityChanged?.invoke(true)

    if (items.isEmpty()) {
        // Si está vacío, pide foco en el propio contenedor para poder cerrarlo con Atrás/Arriba
        overlayContainer.isFocusable = true
        overlayContainer.requestFocus()
        return
    }

    overlayContainer.isFocusable = false
        val targetIndex = items.indexOfFirst { it.isCurrent }.coerceAtLeast(0)
        val targetView = cardsRow.getChildAt(targetIndex)
        targetView?.post {
            targetView.requestFocus()
            horizontalScroll.smoothScrollTo((targetView.left - dp(48)).coerceAtLeast(0), 0)
        }
    }

    fun hide() {
        if (!isVisible) return

        overlayContainer.animate()
            .alpha(0f)
            .setDuration(150)
            .withEndAction {
                overlayContainer.visibility = View.GONE
                onVisibilityChanged?.invoke(false)
                previousFocusView?.requestFocus()
            }
            .start()
    }

    fun handleBackKey(event: KeyEvent): Boolean {
        if (isVisible && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) hide()
            return true
        }
        return false
    }

    /**
     * Llamar en onDestroy() del player: limpia memoria volátil y cancela red
     */
    fun release() {
        engine.clear()
        cardsRow.removeAllViews()
        items = emptyList()
    }

    private fun setItems(newItems: List<NextItem>) {
        items = newItems
        cardsRow.removeAllViews()

        newItems.forEachIndexed { index, item ->
            val card = createCard(item, index == newItems.lastIndex)
            cardsRow.addView(card)
        }
    }

    private fun createCard(item: NextItem, isLast: Boolean): View {
        val cardWidth = dp(230)
        val thumbHeight = dp(129)

        val cardContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            clipChildren = false
            layoutParams = LinearLayout.LayoutParams(
                cardWidth,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = if (isLast) 0 else dp(18)
            }
        }

        val thumbFrame = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(cardWidth, thumbHeight)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#202124"))
                cornerRadius = dp(10).toFloat()
            }
            clipToOutline = true
        }

        val imageView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        onLoadImage?.invoke(imageView, item.thumbnailUrl)

        val badgeView = TextView(context).apply {
            text = if (item.isCurrent) "▶ ${item.badge}" else item.badge
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                setColor(
                    if (item.isCurrent) Color.parseColor("#E50914")
                    else Color.parseColor("#CC121824")
                )
                cornerRadius = dp(6).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                setMargins(dp(8), 0, 0, dp(8))
            }
        }

        thumbFrame.addView(imageView)
        thumbFrame.addView(badgeView)

        val titleView = TextView(context).apply {
            text = item.title
            setTextColor(if (item.isCurrent) Color.WHITE else Color.parseColor("#D0D5DD"))
            textSize = 13f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(2), dp(8), dp(2), 0)
        }

        cardContainer.addView(thumbFrame)
        cardContainer.addView(titleView)

        cardContainer.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) 1.06f else 1.0f
            v.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
            titleView.setTextColor(if (hasFocus || item.isCurrent) Color.WHITE else Color.parseColor("#98A2B3"))
        }

        cardContainer.setOnClickListener {
            hide()
            val stremioUri = buildStremioLink(item)
            if (stremioUri != null) {
                onLaunchStremioLink(stremioUri)
            }
        }

        return cardContainer
    }

    private fun buildStremioLink(item: NextItem): String? {
        @Suppress("UNCHECKED_CAST")
        val data = item.payload as? Map<String, Any?> ?: return null
        val tt = data["imdbId"] as? String ?: return null
        val type = data["mediaType"] as? String ?: "movie"

        return if (type.equals("series", ignoreCase = true)) {
            val s = data["season"] ?: 1
            val e = data["episode"] ?: 1
            "stremio:///detail/series/$tt/$tt:$s:$e"
        } else {
            "stremio:///detail/movie/$tt"
        }
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
