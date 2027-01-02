package com.streamnext.tv.next

import android.content.Context
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnext.tv.R
import android.widget.FrameLayout
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.graphics.drawable.GradientDrawable
import android.transition.TransitionManager
import android.util.TypedValue
import android.widget.LinearLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import android.view.animation.DecelerateInterpolator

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
    compactTitle.text = rawTitle.ifBlank { "Catálogo" }

    if (mediaType.equals("series", ignoreCase = true)) {
        bindSeries(imdbId, rawTitle, season, currentEpisode)
    } else {
        bindMovie(imdbId, rawTitle)
    }
}

fun updateTimeLabel(text: String) {
    compactTime.text = text
}

fun show() {
    if (isVisible) return

    previousFocusView = rootContainer.findFocus()
    overlayRoot.visibility = View.VISIBLE
    overlayRoot.bringToFront()
    overlayRoot.animate().alpha(1f).setDuration(180).start()
    onVisibilityChanged?.invoke(true)

    if (currentRows.isEmpty()) {
        val ctx = NextSession.current
        bindMedia(
            imdbId = ctx.imdbId,
            mediaType = ctx.mediaType,
            rawTitle = ctx.title.ifBlank { "Catálogo" },
            season = ctx.season,
            currentEpisode = ctx.episode
        )
    } else {
        overlayRoot.isFocusable = false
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
    currentRows = emptyList()
}

// ------------------------------------------------------------
// Helpers privados de carga (van aquí, después de release)
// ------------------------------------------------------------

private fun bindSeries(
    imdbId: String,
    rawTitle: String,
    season: Int,
    currentEpisode: Int
) {
    val cleanTt = imdbId.trim().substringBefore(":")
    currentSeriesTt = cleanTt
    currentSeason = season

    seriesEngine.loadForSeriesPlayback(
        imdbId = cleanTt,
        season = season,
        currentEpisode = currentEpisode,
        onCatalog = { catalog ->
            val catalogRow = OverlayRow.Cards(
                title = "LAT-ADD Series",
                tag = "",
                isPosterStyle = true,
                items = catalog
            )
            currentRows = listOf(catalogRow)
            sectionsAdapter.submitRows(currentRows)
            if (isVisible && currentRows.isNotEmpty()) focusFirstCard()
        },
        onEpisodes = { header, episodes ->
            val episodesRow = OverlayRow.Cards(
                title = header,
                tag = "",
                isPosterStyle = false,
                items = episodes
            )
            val catalogRow = currentRows.firstOrNull()
            currentRows = buildList {
                if (catalogRow != null) add(catalogRow)
                add(episodesRow)
            }
            sectionsAdapter.submitRows(currentRows)
            if (isVisible && currentRows.isNotEmpty()) focusFirstCard()
        }
    )
}

private fun bindMovie(imdbId: String, rawTitle: String) {
    val cleanTt = imdbId.trim().substringBefore(":")

    movieEngine.loadForMoviePlayback(
        imdbId = cleanTt,
        rawTitle = rawTitle,
        onCatalog = { catalog ->
            val catalogRow = OverlayRow.Cards(
                title = "LAT-ADD Movies",
                tag = "",
                isPosterStyle = true,
                items = catalog
            )
            currentRows = listOf(catalogRow)
            sectionsAdapter.submitRows(currentRows)
            if (isVisible && currentRows.isNotEmpty()) focusFirstCard()
        },
        onRelated = { header, related ->
            val relatedRow = OverlayRow.Cards(
                title = header,
                tag = "",
                isPosterStyle = true,
                items = related
            )
            val catalogRow = currentRows.firstOrNull()
            currentRows = buildList {
                if (catalogRow != null) add(catalogRow)
                add(relatedRow)
            }
            sectionsAdapter.submitRows(currentRows)
            if (isVisible && currentRows.isNotEmpty()) focusFirstCard()
        }
    )
}
    
    private fun focusFirstCard() {
        rowsViewport.post {
            val firstRowView = rowsViewport.findViewHolderForAdapterPosition(0)?.itemView
            val firstRail = firstRowView?.findViewById<RecyclerView>(R.id.cardsRail)
            firstRail?.post {
                firstRail.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            }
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
}
