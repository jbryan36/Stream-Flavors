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

    private val overlayRoot: View
    private val compactTitle: TextView
    private val compactTime: TextView
    private val rowsViewport: RecyclerView
    private val sectionsAdapter: NextSectionsAdapter

    private var currentRows: List<OverlayRow> = emptyList()
    private var previousFocusView: View? = null

    val isVisible: Boolean
        get() = overlayRoot.visibility == View.VISIBLE

    init {
        overlayRoot = LayoutInflater.from(context)
            .inflate(R.layout.overlay_tv_next, rootContainer, false)
            .apply {
                visibility = View.GONE
                alpha = 0f
                elevation = 24f
            }

        compactTitle = overlayRoot.findViewById(R.id.compactTitle)
        compactTime = overlayRoot.findViewById(R.id.compactTime)
        rowsViewport = overlayRoot.findViewById(R.id.rowsViewport)

        sectionsAdapter = NextSectionsAdapter(
            onLoadImage = { imageView, url ->
                if (onLoadImage != null) {
                    onLoadImage.invoke(imageView, url)
                } else {
                    artworkLoader.loadOptimizedThumbnail(
                        imageView = imageView,
                        existingPosterUrl = url,
                        imdbId = url,
                        title = url.orEmpty(),
                        year = null,
                        mediaType = "series",
                        placeholderResId = android.R.color.darker_gray
                    )
                }
            },
            onSeasonSelected = { _ ->
                // Reservado para el paso 2 cuando conectemos SeriesNextEngine
            },
            onItemClick = { item ->
                hide()
                buildStremioLink(item)?.let { stremioUri ->
                    onLaunchStremioLink(stremioUri)
                }
            }
        )

        rowsViewport.apply {
            layoutManager = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
            itemAnimator = null
            adapter = sectionsAdapter

            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    val focusedChild = focusedChild ?: return@setOnKeyListener false
                    val currentPos = getChildAdapterPosition(focusedChild)
                    if (currentPos > 0) {
                        val targetPos = currentPos - 1
                        scrollToPosition(targetPos)
                        post {
                            val prevRow = findViewHolderForAdapterPosition(targetPos)?.itemView
                            val prevRail = prevRow?.findViewById<RecyclerView>(R.id.cardsRail)
                            prevRail?.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                        }
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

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
        bindSeries(imdbId, season, currentEpisode)
    } else {
        bindMovie(imdbId, rawTitle)
    }
}
        val config = WatchNextConfigReader.readConfig(
            context = context,
            fallbackTmdbKey = "",
            fallbackAddonUrl = "https://strem.io"
        )

        engine.loadSectionsForPlayback(baseUrl = config.addonUrl) { sections ->
            val rows = sections.map { section ->
                OverlayRow.Cards(
                    title = section.title,
                    tag = "",
                    isPosterStyle = section.isPosterStyle,
                    items = section.items
                )
            }
            currentRows = rows
            sectionsAdapter.submitRows(rows)

            if (isVisible && rows.isNotEmpty()) {
                focusFirstCard()
            }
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
            overlayRoot.isFocusable = true
            overlayRoot.requestFocus()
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
        engine.clear()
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
