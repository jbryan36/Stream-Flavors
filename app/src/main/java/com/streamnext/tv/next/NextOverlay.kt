package com.streamnext.tv.next

import android.content.Context
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.streamnext.tv.R
import android.widget.FrameLayout
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.text.TextUtils

class NextOverlay(
    private val rootContainer: ViewGroup,
    private val onLoadImage: ((ImageView, String?) -> Unit)? = null,
    private val onLaunchStremioLink: (String) -> Unit,
    private val onVisibilityChanged: ((Boolean) -> Unit)? = null
) {
    private val context: Context = rootContainer.context
    private val movieEngine = MovieNextEngine(context)
    private val seriesEngine = SeriesNextEngine(context)
    private val artworkLoader = NextArtworkLoader()

    private val overlayRoot: FrameLayout
    private val verticalScroll: ScrollView
    private val rowsContainer: LinearLayout

    private var catalogSections: List<NextSection> = emptyList()
    private var seriesTopSection: NextSection? = null
    private var previousFocusView: View? = null
    private var currentSeriesTt: String? = null
    private var currentSeason: Int = 1

    val isVisible: Boolean
        get() = overlayRoot.visibility == View.VISIBLE

    init {
        val bgGradient = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.parseColor("#B3000000"),
                Color.parseColor("#EB000000")
            )
        )

        overlayRoot = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            background = bgGradient
            visibility = View.GONE
            alpha = 0f
            elevation = 24f
            clipChildren = false
            clipToPadding = false
        }

        verticalScroll = ScrollView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isVerticalScrollBarEnabled = false
            isFocusable = false
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(285), 0, dp(40))
        }

        rowsContainer = LinearLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        verticalScroll.addView(rowsContainer)
        overlayRoot.addView(verticalScroll)
        rootContainer.addView(overlayRoot)
    }
    /**
     * Paso 1: Carga el catálogo permanente del addon guardado en WatchNextConfigReader
     */
    fun bindMedia(
        imdbId: String,
        mediaType: String,
        rawTitle: String,
        season: Int = 1,
        currentEpisode: Int = 1
    ) {
        if (mediaType.equals("series", ignoreCase = true)) {
            bindSeries(imdbId, season, currentEpisode)
        } else {
            bindMovie(imdbId, rawTitle)
        }
    }

    fun updateTimeLabel(text: String) {
        // Conservado por compatibilidad con PlayerActivity y MpvActivity
    }

    fun show() {
        if (isVisible) return

        previousFocusView = rootContainer.findFocus()
        overlayRoot.visibility = View.VISIBLE
        overlayRoot.bringToFront()
        overlayRoot.animate().alpha(1f).setDuration(180).start()
        onVisibilityChanged?.invoke(true)

        if (rowsContainer.childCount == 0) {
            val ctx = NextSession.current
            bindMedia(
                imdbId = ctx.imdbId,
                mediaType = ctx.mediaType,
                rawTitle = ctx.title.ifBlank { "Catálogo" },
                season = ctx.season,
                currentEpisode = ctx.episode
            )
        } else {
            focusFirstCard()
        }
    }

    fun hide() {
        if (!isVisible) return

        overlayRoot.animate()
            .alpha(0f)
            .setDuration(150)
            .withEndAction {
                overlayRoot.visibility = View.GONE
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

    fun release() {
        movieEngine.clear()
        seriesEngine.clear()
        artworkLoader.release()
        rowsContainer.removeAllViews()
    }

    private fun bindSeries(
        imdbId: String,
        season: Int,
        currentEpisode: Int
    ) {
        val cleanTt = imdbId.trim().substringBefore(":")
        currentSeriesTt = cleanTt
        currentSeason = season
        seriesTopSection = null

        seriesEngine.loadForSeriesPlayback(
            imdbId = cleanTt,
            season = season,
            currentEpisode = currentEpisode,
            onCatalog = { catalog ->
                catalogSections = listOf(
                    NextSection("LAT-ADD Series", isPosterStyle = false, items = catalog)
                )
                rebuildRows()
            },
            onEpisodes = { header, episodes ->
                seriesTopSection = NextSection(header, isPosterStyle = false, items = episodes)
                rebuildRows()
            }
        )
    }

    private fun bindMovie(imdbId: String, rawTitle: String) {
        val cleanTt = imdbId.trim().substringBefore(":")
        seriesTopSection = null

        movieEngine.loadForMoviePlayback(
            imdbId = cleanTt,
            rawTitle = rawTitle,
            onCatalog = { catalog ->
                catalogSections = listOf(
                    NextSection("LAT-ADD Movies", isPosterStyle = false, items = catalog)
                )
                rebuildRows()
            },
            onRelated = { header, related ->
                val base = catalogSections.filterNot { it.title == header }
                catalogSections = base + NextSection(header, isPosterStyle = false, items = related)
                rebuildRows()
            }
        )
    }

    private fun rebuildRows() {
        rowsContainer.removeAllViews()
        val allSections = buildList {
            seriesTopSection?.let { add(it) }
            addAll(catalogSections)
        }

        allSections.forEachIndexed { rowIndex, section ->
            if (section.items.isNotEmpty()) {
                rowsContainer.addView(createSectionView(section, rowIndex))
            }
        }

        if (isVisible && rowsContainer.childCount > 0) {
            focusFirstCard()
        }
    }

    private fun createSectionView(section: NextSection, rowIndex: Int): View {
        val sectionBox = LinearLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(20)
            }
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        val header = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(48)
                bottomMargin = dp(10)
            }
            text = section.title
            setTextColor(Color.parseColor("#F3F4F6"))
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setShadowLayer(4f, 0f, 2f, Color.BLACK)
        }

        val hScroll = HorizontalScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipChildren = false
            clipToPadding = false
            setPadding(dp(48), dp(4), dp(48), dp(4))
        }

        val cardsStrip = LinearLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }

        section.items.forEach { item ->
            cardsStrip.addView(createHorizontalCard(item, rowIndex, hScroll, sectionBox))
        }

        hScroll.addView(cardsStrip)
        sectionBox.addView(header)
        sectionBox.addView(hScroll)
        return sectionBox
    }

    private fun createHorizontalCard(
        item: NextItem,
        rowIndex: Int,
        hScroll: HorizontalScrollView,
        sectionBox: View
    ): View {
        val cardView = LayoutInflater.from(context)
            .inflate(R.layout.item_next_card, sectionBox as? ViewGroup, false)

        val thumbFrame = cardView.findViewById<View>(R.id.thumbFrame)
        val imageView = cardView.findViewById<ImageView>(R.id.cardImage)
        val badgeView = cardView.findViewById<TextView>(R.id.thumbBadge)
        val progressView = cardView.findViewById<android.widget.ProgressBar>(R.id.thumbProgress)
        val titleView = cardView.findViewById<TextView>(R.id.cardTitle)
        val subView = cardView.findViewById<TextView>(R.id.cardSub)

        cardView.layoutParams = LinearLayout.LayoutParams(dp(268), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(18)
        }
        thumbFrame?.layoutParams?.height = dp(150)

        badgeView?.apply {
            text = if (item.isCurrent) "▶ ${item.badge}" else item.badge
            visibility = if (item.badge.isBlank()) View.GONE else View.VISIBLE
        }

        val pct = item.progressPercent ?: 0
        progressView?.apply {
            visibility = if (pct in 1..99) View.VISIBLE else View.GONE
            progress = pct
        }

        titleView?.text = item.title
        subView?.apply {
            text = item.subtitle.orEmpty()
            visibility = if (item.subtitle.isNullOrBlank()) View.GONE else View.VISIBLE
        }

        if (imageView != null) {
            if (onLoadImage != null) {
                onLoadImage.invoke(imageView, item.thumbnailUrl)
            } else {
                artworkLoader.loadOptimizedThumbnail(
                    imageView = imageView,
                    existingPosterUrl = item.thumbnailUrl,
                    imdbId = item.id,
                    title = item.title,
                    year = item.badge,
                    mediaType = "series",
                    placeholderResId = android.R.color.darker_gray
                )
            }
        }

        cardView.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) 1.04f else 1.0f
            v.animate().scaleX(scale).scaleY(scale).setDuration(130).start()
            if (hasFocus) {
                hScroll.smoothScrollTo((v.left - dp(48)).coerceAtLeast(0), 0)
                verticalScroll.smoothScrollTo(0, (sectionBox.top - dp(16)).coerceAtLeast(0))
            }
        }

        cardView.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP && rowIndex == 0) {
                hide()
                return@setOnKeyListener true
            }
            false
        }

        cardView.setOnClickListener {
            hide()
            buildStremioLink(item)?.let { stremioUri ->
                onLaunchStremioLink(stremioUri)
            }
        }

        return cardView
    }

    private fun focusFirstCard() {
        rowsContainer.post {
            val firstSection = rowsContainer.getChildAt(0) as? ViewGroup ?: return@post
            val hScroll = firstSection.getChildAt(1) as? HorizontalScrollView ?: return@post
            val strip = hScroll.getChildAt(0) as? ViewGroup ?: return@post
            strip.getChildAt(0)?.requestFocus()
        }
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

