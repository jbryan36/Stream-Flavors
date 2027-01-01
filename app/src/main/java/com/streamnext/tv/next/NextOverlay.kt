package com.streamnext.tv.next

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnext.tv.R
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class NextOverlay(
    private val context: Context,
    private val container: ViewGroup,
    private val catalogEngine: NextEngine,
    private val seriesEngine: SeriesNextEngine,
    private val onLoadImage: ((ImageView, String?) -> Unit)? = null,
    private val onLaunchStremioLink: (String, NextItem) -> Unit,
    private val onRequestReturnToTvUi: () -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val imageExecutor = Executors.newFixedThreadPool(3)
    private val bitmapCache = object : android.util.LruCache<String, Bitmap>(24) {}

    private var rootView: View? = null
    private var drawerView: View? = null
    private var compactTitle: TextView? = null
    private var compactTime: TextView? = null
    private var rowsViewport: RecyclerView? = null

    private var isShowing = false
    private var currentImdbId: String = ""
    private var currentMediaType: String = "movie"
    private var currentTitle: String = ""
    private var currentSeason: Int = 1
    private var currentEpisode: Int = 1
    private var availableSeasons: List<Int> = emptyList()

    private var catalogRows: List<OverlayRow.Cards> = emptyList()
    private var episodeRows: List<OverlayRow.Cards> = emptyList()

    private var pendingSeasonDebounce: Runnable? = null

    private val adapter: NextSectionsAdapter by lazy {
        NextSectionsAdapter(
            onLoadImage = { imageView, url ->
                val custom = onLoadImage
                if (custom != null) custom(imageView, url) else loadOptimizedThumbnail(imageView, url)
            },
            onSeasonSelected = { season -> scheduleSeasonChange(season, immediate = true) },
            onItemClick = { item -> handleItemClick(item) }
        )
    }

    init {
        inflateIfNeeded()
    }

    private fun inflateIfNeeded() {
        if (rootView != null) return
        val inflated = LayoutInflater.from(context).inflate(R.layout.overlay_tv_next, container, false)
        container.addView(inflated)
        rootView = inflated
        drawerView = inflated.findViewById(R.id.tvNextDrawer)
        compactTitle = inflated.findViewById(R.id.compactTitle)
        compactTime = inflated.findViewById(R.id.compactTime)
        rowsViewport = inflated.findViewById<RecyclerView>(R.id.rowsViewport)?.apply {
            layoutManager = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
            itemAnimator = null
            adapter = this@NextOverlay.adapter
        }
        inflated.visibility = View.GONE
        drawerView?.translationY = 600f
    }

    fun updateNowPlayingMetadata(title: String, positionMs: Long, durationMs: Long) {
        currentTitle = title
        compactTitle?.text = title.ifBlank { "Reproduciendo" }
        if (durationMs > 0L) {
            val remMs = (durationMs - positionMs).coerceAtLeast(0L)
            compactTime?.text = "• ${formatTime(positionMs)} / ${formatTime(durationMs)} (-${formatTime(remMs)})"
        } else {
            compactTime?.text = ""
        }
    }

    fun bindMedia(
        imdbId: String?,
        mediaType: String?,
        rawTitle: String?,
        season: Int = 1,
        currentEpisode: Int = 1
    ) {
        currentImdbId = imdbId?.trim()?.substringBefore(":").orEmpty()
        currentMediaType = mediaType?.trim()?.lowercase().orEmpty().ifBlank {
            if (currentImdbId.contains(":")) "series" else "movie"
        }
        currentTitle = rawTitle?.trim().orEmpty()
        this.currentSeason = season.coerceAtLeast(1)
        this.currentEpisode = currentEpisode.coerceAtLeast(1)
        compactTitle?.text = currentTitle.ifBlank { "A continuación" }

        // 1. Catálogos del addon (siempre disponibles, incluso sin tt...)
        catalogEngine.loadCatalogSections { sections ->
            catalogRows = sections.map { sec ->
                OverlayRow.Cards(
                    title = sec.title,
                    tag = "Addon",
                    isPosterStyle = sec.isPosterStyle,
                    items = sec.items
                )
            }
            rebuildRowsAndSubmit()
        }

        // 2. Si es serie con IMDb ID válido, cargar temporadas y episodios en su motor dedicado
        if (currentMediaType == "series" && currentImdbId.startsWith("tt")) {
            seriesEngine.loadSeasonsAndEpisodes(
                imdbId = currentImdbId,
                initialSeason = this.currentSeason,
                currentEpisode = this.currentEpisode
            ) { seasons, episodes ->
                availableSeasons = seasons.ifEmpty { listOf(this.currentSeason) }
                episodeRows = if (episodes.isNotEmpty()) {
                    listOf(
                        OverlayRow.Cards(
                            title = "Episodios • Temporada ${this.currentSeason}",
                            tag = "Cinemeta",
                            isPosterStyle = false,
                            items = episodes
                        )
                    )
                } else {
                    emptyList()
                }
                rebuildRowsAndSubmit()
            }
        } else {
            availableSeasons = emptyList()
            episodeRows = emptyList()
            rebuildRowsAndSubmit()
        }
    }

    fun show() {
        inflateIfNeeded()
        val root = rootView ?: return
        val drawer = drawerView ?: return

        if (catalogRows.isEmpty() && episodeRows.isEmpty()) {
            compactTitle?.text = currentTitle.ifBlank { "Cargando catálogo..." }
        }

        isShowing = true
        root.visibility = View.VISIBLE
        drawer.animate()
            .translationY(0f)
            .setDuration(240L)
            .withEndAction {
                rowsViewport?.requestFocus()
            }
            .start()
    }

    fun hide() {
        val root = rootView ?: return
        val drawer = drawerView ?: return
        pendingSeasonDebounce?.let { mainHandler.removeCallbacks(it) }
        isShowing = false
        drawer.animate()
            .translationY(drawer.height.takeIf { it > 0 }?.toFloat() ?: 600f)
            .setDuration(200L)
            .withEndAction {
                if (!isShowing) root.visibility = View.GONE
            }
            .start()
    }

    fun isVisible(): Boolean = isShowing

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!isShowing || event.action != KeyEvent.ACTION_DOWN) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                hide()
                onRequestReturnToTvUi()
                true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                val rv = rowsViewport ?: return false
                val lm = rv.layoutManager as? LinearLayoutManager ?: return false
                val firstVisible = lm.findFirstCompletelyVisibleItemPosition()
                if (firstVisible <= 0 && !rv.canScrollVertically(-1)) {
                    hide()
                    onRequestReturnToTvUi()
                    true
                } else {
                    false
                }
            }
            else -> false
        }
    }

    private fun scheduleSeasonChange(season: Int, immediate: Boolean) {
        if (season == currentSeason && episodeRows.isNotEmpty()) return
        currentSeason = season
        pendingSeasonDebounce?.let { mainHandler.removeCallbacks(it) }

        val task = Runnable {
            if (!currentImdbId.startsWith("tt")) return@Runnable
            seriesEngine.loadSeasonEpisodesOnDemand(
                imdbId = currentImdbId,
                season = season,
                currentEpisode = currentEpisode
            ) { header, episodes ->
                episodeRows = listOf(
                    OverlayRow.Cards(
                        title = header,
                        tag = "Cinemeta",
                        isPosterStyle = false,
                        items = episodes
                    )
                )
                rebuildRowsAndSubmit()
            }
        }
        pendingSeasonDebounce = task
        mainHandler.postDelayed(task, if (immediate) 0L else 250L)
    }

    private fun rebuildRowsAndSubmit() {
        val combined = mutableListOf<OverlayRow>()
        val isSeries = currentMediaType == "series" && currentImdbId.startsWith("tt")

        if (isSeries) {
            val seasons = availableSeasons.ifEmpty { listOf(currentSeason) }
            combined += OverlayRow.SeasonChips(
                title = "Temporadas • ${currentTitle.substringBefore("—").trim().ifBlank { "Serie" }}",
                seasons = seasons,
                selectedSeason = currentSeason
            )
            combined += episodeRows
        }

        combined += catalogRows
        mainHandler.post {
            adapter.submitRows(combined)
        }
    }

    private fun handleItemClick(item: NextItem) {
        val payload = item.payload as? Map<*, *>
        if (payload?.get("kind") == "episodes_ondemand") {
            val targetSeason = (payload["season"] as? Int) ?: currentSeason
            scheduleSeasonChange(targetSeason, immediate = true)
            return
        }
        val link = buildStremioLink(item)
        hide()
        onLaunchStremioLink(link, item)
    }

    private fun buildStremioLink(item: NextItem): String {
        val payload = item.payload as? Map<*, *>
        val id = (payload?.get("imdbId") as? String)?.takeIf { it.isNotBlank() } ?: item.id
        val type = (payload?.get("mediaType") as? String)?.takeIf { it.isNotBlank() } ?: "movie"
        val season = payload?.get("season") as? Int
        val episode = payload?.get("episode") as? Int
        return if (type == "series" && season != null && episode != null) {
            "stremio:///detail/series/$id/$id:$season:$episode"
        } else {
            "stremio:///detail/$type/$id/$id"
        }
    }

    private fun loadOptimizedThumbnail(imageView: ImageView, url: String?) {
        imageView.tag = url
        imageView.setImageDrawable(null)
        if (url.isNullOrBlank()) return

        bitmapCache.get(url)?.let {
            imageView.setImageBitmap(it)
            return
        }

        imageExecutor.execute {
            val bmp = try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 8000
                    instanceFollowRedirects = true
                }
                conn.inputStream.use { input ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                    BitmapFactory.decodeStream(input, null, opts)
                }
            } catch (_: Exception) {
                null
            }
            if (bmp != null) {
                bitmapCache.put(url, bmp)
                mainHandler.post {
                    if (imageView.tag == url) imageView.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    fun release() {
        pendingSeasonDebounce?.let { mainHandler.removeCallbacks(it) }
        imageExecutor.shutdownNow()
        bitmapCache.evictAll()
        rootView?.let { container.removeView(it) }
        rootView = null
    }
}
