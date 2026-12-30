package com.streamnext.tv.ui

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.animation.AccelerateDecelerateInterpolator
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListPopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnext.tv.R
import com.streamnext.tv.data.AddonStream
import com.streamnext.tv.data.SeriesMetaClient
import com.streamnext.tv.data.SingleAddonResolver
import com.streamnext.tv.data.FlavorDlResolver
import com.streamnext.tv.data.StreamTextParser
import com.streamnext.tv.data.TmdbClient
import com.streamnext.tv.data.WatchNextConfigReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class OverlayActivity : FragmentActivity() {

    companion object {
        private const val TAG = "StreamNextAddon"
        private const val DEBOUNCE_MS = 1800L
        private const val PLAYER_COOLDOWN_MS = 2500L
    }

    private val tempAddonUrl = "https://addon-unico-ejemplo.local"

    private val resolver by lazy {
        val config = WatchNextConfigReader.readConfig(
            context = this,
            fallbackTmdbKey = "",
            fallbackAddonUrl = tempAddonUrl
        )
        SingleAddonResolver(
            addonBaseUrl = config.addonUrl,
            tmdbKey = config.tmdbKey
        )
    }

    private val addonLabel: String by lazy {
        val config = WatchNextConfigReader.readConfig(
            context = this,
            fallbackTmdbKey = "",
            fallbackAddonUrl = tempAddonUrl
        )
        runCatching {
            android.net.Uri.parse(config.addonUrl).host
                ?.removePrefix("www.")
                ?.substringBefore(".")
                ?.replaceFirstChar { it.uppercase(Locale.ROOT) }
        }.getOrNull().orEmpty().ifBlank { "Addon" }
    }

    private val dlResolvers: List<com.streamnext.tv.data.FlavorDlResolver> by lazy {
        listOf(
            com.streamnext.tv.data.PrimeDlResolver(this),
            com.streamnext.tv.data.NetflixDlResolver(this),
            com.streamnext.tv.data.DisneyDlResolver(this),
            com.streamnext.tv.data.AppleTvDlResolver(this),
            com.streamnext.tv.data.HuluDlResolver(this)
        )
    }

    private val _uiState = MutableStateFlow(StreamUiState())
    val uiState: StateFlow<StreamUiState> = _uiState

    private lateinit var statusChip: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var sourcesRecyclerView: RecyclerView
    private lateinit var playButton: Button
    private lateinit var playAmbientGlow: View
    private lateinit var sourceAdapter: SourceAdapter
    private lateinit var seasonSelector: Button
    private lateinit var episodeSelector: Button

    private var lockedSeriesKey: String? = null
    private var currentSeason: Int = 1
    private var currentEpisode: Int = 1
    private var seriesEpisodes: List<SeriesMetaClient.Episode> = emptyList()
    private var loadedSeriesId: String? = null
    private var initialFocusApplied: Boolean = false
    private var playGlowAnimator: ObjectAnimator? = null

    private var currentTitle: String = ""
    private var fetchJob: Job? = null

    private var lastIncomingUri: String? = null
    private var lastIncomingAtMs: Long = 0L
    private var activeStreamId: String? = null

    private var isLaunchingPlayer: Boolean = false
    private var lastLaunchedUrl: String? = null
    private var lastLaunchedAtMs: Long = 0L

    private data class EpisodeTarget(
        val season: Int?,
        val episode: Int?
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_stream_sidebar)

        seasonSelector = findViewById(R.id.btn_season_selector)
        seasonSelector.setOnClickListener { openSeasonPicker() }

        episodeSelector = findViewById(R.id.btn_episode_selector)
        episodeSelector.setOnClickListener { openEpisodePicker() }

        statusChip = findViewById(R.id.tv_status_chip)
        statusSubtitle = findViewById(R.id.tv_status_subtitle)
        sourcesRecyclerView = findViewById(R.id.rv_sources)
        playButton = findViewById(R.id.btn_play)
        playAmbientGlow = findViewById(R.id.play_ambient_glow)

        playButton.setOnFocusChangeListener { _, _ ->
        refreshPlayGlowAnimation()
        }

        sourceAdapter = SourceAdapter { selectedItem ->
            _uiState.value = _uiState.value.copy(
                selectedSourceId = selectedItem.id,
                statusDetail = "Seleccionado: ${selectedItem.quality} · ${selectedItem.sourceName}"
            )
            playButton.isEnabled = true
            playButton.postDelayed( {
                playButton.requestFocus()
            }, 60L)
        }

        sourcesRecyclerView.apply {
            layoutManager = LinearLayoutManager(this@OverlayActivity)
            adapter = sourceAdapter
            itemAnimator = null
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }

        playButton.setOnClickListener { launchSelectedSource() }

        observeState()
        routeIncomingIntent(intent, isNewIntent = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        routeIncomingIntent(intent, isNewIntent = true)
    }

    //override fun onResume() {
        //super.onResume()
        //isLaunchingPlayer = false
    //}

    private fun routeIncomingIntent(incoming: Intent?, isNewIntent: Boolean = false) {
        val dataUri = incoming?.data
        Log.e("PrimeDlTrace", "0. ENTRADA OVERLAY -> action=${incoming?.action} | data=$dataUri")

        if (dataUri == null) {
            if (_uiState.value.sources.isEmpty()) {
                _uiState.value = StreamUiState(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "En espera",
                    statusDetail = "Esperando enlace desde Google TV.",
                    isPlayEnabled = false
                )
            }
            return
        }

        val uriString = dataUri.toString()
        val now = SystemClock.elapsedRealtime()
        if (uriString == lastIncomingUri && (now - lastIncomingAtMs) < DEBOUNCE_MS) {
            Log.d(TAG, "Debounce URI ignorado (${now - lastIncomingAtMs}ms): $uriString")
            return
        }
        lastIncomingUri = uriString
        lastIncomingAtMs = now        

        // PRIMERO: Interceptar enlaces directos de Google TV (Amazon, Netflix, Disney+, Apple TV, Hulu)
        val activeResolver = dlResolvers.firstOrNull { it.canHandle(dataUri) }
        if (activeResolver != null) {
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.LOADING,
                badgeText = "Resolviendo",
                statusDetail = "Buscando título en catálogo...",
                isPlayEnabled = false
            )
            fetchJob?.cancel()
            fetchJob = lifecycleScope.launch {
                val resolved = activeResolver.resolve(dataUri)
                if (resolved == null) {
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.ERROR,
                        badgeText = "No encontrado",
                        statusDetail = "No se pudo resolver: $dataUri",
                        isPlayEnabled = false
                    )
                    return@launch
                }
                val isSeries = resolved.type.equals("series", ignoreCase = true)
                val cleanImdb = resolved.imdbId.trim().substringBefore(":")
                val syntheticUri = android.net.Uri.parse("stremio://detail/${resolved.type}/${resolved.imdbId}")
                val enrichedIntent = Intent(incoming).apply {
                    data = syntheticUri
                    putExtra(Intent.EXTRA_TITLE, resolved.title)
                }
                processStremioUri(syntheticUri, enrichedIntent)
            }
            return
        }

        // SEGUNDO: Si no es Amazon, exige stremio://
        if (!dataUri.scheme.equals("stremio", ignoreCase = true)) {
            Log.e("PrimeDlTrace", "IGNORADO (no es stremio ni amazon): $dataUri")
            if (_uiState.value.sources.isEmpty()) {
                _uiState.value = StreamUiState(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "En espera",
                    statusDetail = "Formato no soportado: $dataUri",
                    isPlayEnabled = false
                )
            }            
            return
        }

        processStremioUri(dataUri, incoming)
    }

    private fun processStremioUri(dataUri: android.net.Uri, incoming: Intent?) {
        val segments = dataUri.pathSegments.orEmpty()
        val mediaType = segments.getOrNull(1)?.lowercase(Locale.ROOT).orEmpty()
        val rawId = segments.getOrNull(3) ?: segments.getOrNull(2).orEmpty()
        val imdbBase = rawId.substringBefore(":").trim()

        if (segments.firstOrNull() != "detail" || !imdbBase.startsWith("tt", ignoreCase = true)) {
            Log.w(TAG, "URI stremio:// inválida: $dataUri")
            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.ERROR,
                badgeText = "URI inválida",
                statusDetail = "Formato no soportado: $dataUri",
                isPlayEnabled = false
            )
            return
        }

        val hasEpisodeSuffix = rawId.contains(":")
        val streamId = if (mediaType == "series" && !hasEpisodeSuffix) {
            imdbBase
        } else {
            rawId
        }

        if (streamId == activeStreamId && fetchJob?.isActive == true) {
            Log.d(TAG, "Consulta ya en curso para $streamId, se omite duplicado")
            return
        }

        val target = if (mediaType == "series" && hasEpisodeSuffix) {
            parseEpisodeTarget(mediaType, streamId)
        } else {
            EpisodeTarget(season = null, episode = null)
        }

        lockedSeriesKey = if (mediaType == "series") imdbBase else null
        if (mediaType == "series") loadSeriesEpisodes(imdbBase)

        if (target.season != null && target.season > 0) currentSeason = target.season
        if (target.episode != null && target.episode > 0) currentEpisode = target.episode

        if (mediaType == "series") {
            seasonSelector.visibility = View.VISIBLE
            seasonSelector.text = "Temporada $currentSeason • ▾"
            episodeSelector.visibility = View.VISIBLE
            episodeSelector.text = "EP ${currentEpisode.toString().padStart(2, '0')} • ▾"
        } else {
            seasonSelector.visibility = View.GONE
            episodeSelector.visibility = View.GONE
        }

        currentTitle = incoming?.getStringExtra(Intent.EXTRA_TITLE)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: imdbBase

        Log.d(
            TAG,
            "Entrada STREMIO_URI -> type=$mediaType id=$streamId target=$target title=$currentTitle"
        )
        fetchStreamsFromAddon(
            mediaType = mediaType,
            streamId = streamId,
            imdbId = imdbBase,
            target = target
        )
    }

    private fun loadSeriesEpisodes(imdbId: String) {
        if (loadedSeriesId == imdbId && seriesEpisodes.isNotEmpty()) return
        lifecycleScope.launch {
            var eps = withContext(Dispatchers.IO) {
                runCatching { SeriesMetaClient.episodes(imdbId) }.getOrDefault(emptyList())
            }
            if (eps.isEmpty()) {
                val key = WatchNextConfigReader.readConfig(
                    context = this@OverlayActivity,
                    fallbackTmdbKey = "",
                    fallbackAddonUrl = tempAddonUrl
                ).tmdbKey
                if (key.length >= 10) {
                    eps = withContext(Dispatchers.IO) {
                        val client = TmdbClient(key)
                        val tmdbId = client.tmdbIdFromImdb(imdbId)
                        if (tmdbId != null) client.seriesEpisodes(tmdbId) else emptyList()
                    }
                }
            }
            seriesEpisodes = eps
            loadedSeriesId = imdbId
            Log.d(TAG, "Episodios cargados para $imdbId: ${eps.size}")
        }
    }

    private fun parseEpisodeTarget(mediaType: String, streamId: String): EpisodeTarget {
        if (mediaType != "series") return EpisodeTarget(null, null)
        val parts = streamId.split(":")
        val season = parts.getOrNull(1)?.toIntOrNull()
        val episode = parts.getOrNull(2)?.toIntOrNull()
        return EpisodeTarget(season, episode)
    }

    private fun fetchStreamsFromAddon(
        mediaType: String,
        streamId: String,
        imdbId: String,
        target: EpisodeTarget
    ) {
        fetchJob?.cancel()
        activeStreamId = streamId
        initialFocusApplied = false

        _uiState.value = StreamUiState(
            badgeType = StatusBadgeType.LOADING,
            badgeText = "Cargando",
            statusDetail = "Consultando addon para $currentTitle...",
            isPlayEnabled = false
        )

        fetchJob = lifecycleScope.launch {
            val result = resolver.fetchStreams(
                tmdbId = "",
                mediaType = mediaType,
                imdbId = streamId.ifBlank { imdbId }
            )

            result.onSuccess { fetched ->
                val filtered = filterAndRankStreams(fetched, mediaType, target)
                if (filtered.isEmpty()) {
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.ERROR,
                        badgeText = "Sin fuentes",
                        statusDetail = "Sin streams válidos para $currentTitle.",
                        isPlayEnabled = false
                    )
                } else {
                    val mapped = mapStreams(filtered, mediaType)
                    val epLabel = if (target.season != null && target.episode != null) {
                        " · S${target.season.toString().padStart(2, '0')}E${target.episode.toString().padStart(2, '0')}"
                    } else {
                        ""
                    }
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.READY,
                        badgeText = "Ready",
                        statusDetail = "${mapped.size} fuente(s)$epLabel para $currentTitle",
                        sources = mapped,
                        selectedSourceId = mapped.first().id,
                        isPlayEnabled = true
                    )
                }
            }.onFailure { error ->
                Log.e(TAG, "Error consultando addon: ${error.message}", error)
                _uiState.value = StreamUiState(
                    badgeType = StatusBadgeType.ERROR,
                    badgeText = "Error",
                    statusDetail = error.message ?: "Fallo al consultar el addon.",
                    isPlayEnabled = false
                )
            }
        }
    }

    private fun filterAndRankStreams(
        fetched: List<AddonStream>,
        mediaType: String,
        target: EpisodeTarget
    ): List<AddonStream> {
        val junkRegex = Regex("""\b(cam|ts|telesync|hdcam|trailer|sample|promo)\b""", RegexOption.IGNORE_CASE)
        val sxxExxRegex = Regex("""\bS(\d{1,2})[\s._-]*E(\d{1,3})\b""", RegexOption.IGNORE_CASE)
        val xRegex = Regex("""\b(\d{1,2})x(\d{1,3})\b""", RegexOption.IGNORE_CASE)
        val packRegex = Regex("""\b(complete\s*season|season\s*\d+\s*pack|batch|disc\s*\d+)\b""", RegexOption.IGNORE_CASE)

        val candidates = fetched.filter { stream ->
            val label = "${stream.title} ${stream.quality} ${stream.url}"
            if (stream.url.isBlank()) return@filter false
            if (junkRegex.containsMatchIn(label)) return@filter false

            if (mediaType == "series" && target.season != null && target.episode != null) {
                val matchSxx = sxxExxRegex.find(label)
                val matchX = xRegex.find(label)
                val season = matchSxx?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: matchX?.groupValues?.getOrNull(1)?.toIntOrNull()
                val episode = matchSxx?.groupValues?.getOrNull(2)?.toIntOrNull()
                    ?: matchX?.groupValues?.getOrNull(2)?.toIntOrNull()

                if (season == 0 && target.season != 0) return@filter false

                if (season != null && episode != null) {
                    if (season != target.season || episode != target.episode) return@filter false
                } else if (packRegex.containsMatchIn(label)) {
                    return@filter false
                }
            }
            true
        }

        val pool = if (mediaType == "series" && target.season != null && target.episode != null) {
            candidates
        } else {
            candidates.ifEmpty { fetched.filter { it.url.isNotBlank() } }
        }

        return pool.sortedByDescending { stream ->
            val label = "${stream.title} ${stream.quality}".lowercase(Locale.ROOT)
            var score = 0

            if (mediaType == "series" && target.season != null && target.episode != null) {
                val sTag = "s${target.season.toString().padStart(2, '0')}e${target.episode.toString().padStart(2, '0')}"
                if (label.contains(sTag)) score += 120
            }

            if (label.contains("2160p") || label.contains("4k")) score += 60
            else if (label.contains("1080p")) score += 45
            else if (label.contains("720p")) score += 20

            if (label.contains("rd+") || label.contains("ad+") || label.contains("tb+") || label.contains("cached")) {
                score += 35
            }
            if (label.contains("hevc") || label.contains("x265") || label.contains("h264") || label.contains("x264")) {
                score += 15
            }
            if (junkRegex.containsMatchIn(label)) score -= 200
            score
        }
    }

    private fun mapStreams(fetched: List<AddonStream>, mediaType: String): List<StreamSourceItem> {
        return fetched.mapIndexed { index, item ->
            StreamSourceItem(
                id = item.id.ifBlank { "stream-$index" },
                sourceName = addonLabel,
                releaseTitle = item.title,
                quality = item.quality,
                sizeLabel = StreamTextParser.size(item.title),
                audioLabel = StreamTextParser.audioCodec(item.title),
                languages = StreamTextParser.languages(item.title),
                badges = StreamTextParser.badges(item.title),
                streamUrl = item.url
            )
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            uiState.collect { state ->
                renderStatusChip(state.badgeType, state.badgeText)
                statusSubtitle.text = state.statusDetail
                sourceAdapter.submitList(state.sources, state.selectedSourceId)

                playButton.isEnabled = state.isPlayEnabled
                playButton.alpha = if (state.isPlayEnabled) 1.0f else 0.45f
                refreshPlayGlowAnimation()

                if (state.badgeType == StatusBadgeType.READY && !initialFocusApplied) {
                    initialFocusApplied = true
                    sourcesRecyclerView.post {
                        val firstCard = sourcesRecyclerView.findViewHolderForAdapterPosition(0)?.itemView
                        if (firstCard != null) {
                            firstCard.requestFocus()
                        } else if (state.isPlayEnabled) {
                            playButton.requestFocus()
                        }
                    }
                }
            }
        }
    }

    private fun openSeasonPicker() {
        val seriesKey = lockedSeriesKey ?: return
        if (seriesEpisodes.isEmpty()) {
            Toast.makeText(this, "Cargando temporadas…", Toast.LENGTH_SHORT).show()
            return
        }
        val seasons = seriesEpisodes.map { it.season }.distinct().sorted()
            .ifEmpty { listOf(currentSeason) }
        val labels = seasons.map { "Temporada $it" }
        val checked = seasons.indexOf(currentSeason).coerceAtLeast(0)

        val popup = ListPopupWindow(this).apply {
            anchorView = seasonSelector
            setAdapter(ArrayAdapter(this@OverlayActivity, android.R.layout.simple_list_item_1, labels))
            width = seasonSelector.width.coerceAtLeast(260)
            isModal = true
            setOnItemClickListener { _, _, position, _ ->
                currentSeason = seasons[position]
                seasonSelector.text = "Temporada $currentSeason • ▾"
                val seasonEps = seriesEpisodes.filter { it.season == currentSeason }.sortedBy { it.episode }
                if (seasonEps.none { it.episode == currentEpisode }) {
                    currentEpisode = seasonEps.firstOrNull()?.episode ?: 1
                }
                episodeSelector.text = "EP ${currentEpisode.toString().padStart(2, '0')} • ▾"
                dismiss()

                val nextStreamId = "$seriesKey:$currentSeason:$currentEpisode"
                activeStreamId = null
                lastIncomingUri = null
                initialFocusApplied = false
                fetchStreamsFromAddon(
                    mediaType = "series",
                    streamId = nextStreamId,
                    imdbId = seriesKey,
                    target = EpisodeTarget(currentSeason, currentEpisode)
                )
            }
        }
        popup.show()
        popup.listView?.post {
            popup.listView?.setSelection(checked)
            popup.listView?.requestFocus()
        }
    }

    private fun openEpisodePicker() {
        val seriesKey = lockedSeriesKey ?: return
        if (seriesEpisodes.isEmpty()) {
            Toast.makeText(this, "Cargando episodios…", Toast.LENGTH_SHORT).show()
            return
        }
        val eps = seriesEpisodes.filter { it.season == currentSeason }.sortedBy { it.episode }
        if (eps.isEmpty()) return

        val labels = eps.map { "EP ${it.episode.toString().padStart(2, '0')} · ${it.title}" }
        val checked = eps.indexOfFirst { it.episode == currentEpisode }.coerceAtLeast(0)

        val popup = ListPopupWindow(this).apply {
            anchorView = episodeSelector
            setAdapter(ArrayAdapter(this@OverlayActivity, android.R.layout.simple_list_item_1, labels))
            width = episodeSelector.width.coerceAtLeast(320)
            isModal = true
            setOnItemClickListener { _, _, position, _ ->
                currentEpisode = eps[position].episode
                episodeSelector.text = "EP ${currentEpisode.toString().padStart(2, '0')} • ▾"
                dismiss()

                val nextStreamId = "$seriesKey:$currentSeason:$currentEpisode"
                activeStreamId = null
                lastIncomingUri = null
                initialFocusApplied = false
                fetchStreamsFromAddon(
                    mediaType = "series",
                    streamId = nextStreamId,
                    imdbId = seriesKey,
                    target = EpisodeTarget(currentSeason, currentEpisode)
                )
            }
        }
        popup.show()
        popup.listView?.post {
            popup.listView?.setSelection(checked)
            popup.listView?.requestFocus()
        }
    }

    private fun renderStatusChip(type: StatusBadgeType, text: String) {
        statusChip.visibility = View.VISIBLE
        statusChip.text = text

        when (type) {
            StatusBadgeType.LOADING -> {
                statusChip.isActivated = false
                statusChip.isPressed = false
                statusChip.isClickable = false
                statusChip.isFocusable = false
                statusChip.setOnClickListener(null)
                statusChip.setTextColor(0xFF93C5FD.toInt())
            }
            StatusBadgeType.READY -> {
                statusChip.isActivated = true
                statusChip.isPressed = false
                statusChip.isClickable = false
                statusChip.isFocusable = false
                statusChip.setOnClickListener(null)
                statusChip.setTextColor(0xFF6EE7B7.toInt())
            }
            StatusBadgeType.ERROR -> {
                statusChip.isActivated = false
                statusChip.isPressed = true
                statusChip.isClickable = true
                statusChip.isFocusable = true
                statusChip.setOnClickListener {
                    lastIncomingUri = null
                    activeStreamId = null
                    routeIncomingIntent(intent, isNewIntent = true)
                }
                statusChip.setTextColor(0xFFFCA5A5.toInt())
            }
        }
    }

private fun refreshPlayGlowAnimation() {
    playGlowAnimator?.cancel()

    if (playButton.isEnabled && !playButton.isFocused) {
        playAmbientGlow.alpha = 0.95f
        playGlowAnimator = ObjectAnimator.ofFloat(playAmbientGlow, View.ALPHA, 0.95f, 0.25f).apply {
            duration = 1300L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    } else {
        playAmbientGlow.alpha = 0f
    }
}

override fun onResume() {
    super.onResume()
    isLaunchingPlayer = false
    refreshPlayGlowAnimation()
}

override fun onPause() {
    super.onPause()
    playGlowAnimator?.cancel()
}

override fun onDestroy() {
    playGlowAnimator?.cancel()
    playGlowAnimator = null
    super.onDestroy()
}

    private fun launchSelectedSource() {
        val current = _uiState.value
        val chosen = current.sources.firstOrNull { it.id == current.selectedSourceId }
            ?: current.sources.firstOrNull()
            ?: return

        if (!current.isPlayEnabled) return

        val now = SystemClock.elapsedRealtime()
        if (isLaunchingPlayer) return
        if (chosen.streamUrl == lastLaunchedUrl && (now - lastLaunchedAtMs) < PLAYER_COOLDOWN_MS) {
            Log.d(TAG, "Lanzamiento duplicado bloqueado para ${chosen.streamUrl}")
            return
        }

        isLaunchingPlayer = true
        lastLaunchedUrl = chosen.streamUrl
        lastLaunchedAtMs = now

        val sourceTitles = ArrayList(
            current.sources.map { item ->
                listOf(item.sourceName, item.quality, item.sizeLabel)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
            }
        )
        val sourceUrls = ArrayList(current.sources.map { it.streamUrl })

        val playerIntent = Intent(this, PlayerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(PlayerActivity.EXTRA_STREAM_URL, chosen.streamUrl)
            putExtra(PlayerActivity.EXTRA_STREAM_TITLE, chosen.releaseTitle.substringBefore("·").substringBefore("\n").trim().ifBlank { currentTitle })
            putStringArrayListExtra(PlayerActivity.EXTRA_SOURCE_NAMES, sourceTitles)
            putStringArrayListExtra(PlayerActivity.EXTRA_SOURCE_URLS, sourceUrls)
        }
        startActivity(playerIntent)
        finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            finish()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
