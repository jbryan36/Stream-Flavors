package com.streamnext.tv.ui

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.streamnext.tv.data.AddonStream
import com.streamnext.tv.data.LaunchTest
import com.streamnext.tv.data.ResolvedTitle
import com.streamnext.tv.data.WatchNextConfigReader
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class OverlayActivity : FragmentActivity() {

    private val tempAddonUrl = "https://addon-unico-ejemplo.local"

    private val _uiState = MutableStateFlow(StreamUiState())
    val uiState: StateFlow<StreamUiState> = _uiState

    private data class ResolvedCacheEntry(
        val resolved: ResolvedTitle,
        val streams: List<AddonStream>,
        val cachedAtMs: Long
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(targetIntent: Intent?) {
        val simulate = targetIntent?.getBooleanExtra(EXTRA_SIMULATE_SEQUENCE, false) == true
        val target = targetIntent?.getStringExtra(EXTRA_LAUNCH_TEST).orEmpty()

        lifecycleScope.launch {
            if (!simulate || !target.equals("naruto", ignoreCase = true)) {
                finish()
                return@launch
            }

            _uiState.value = StreamUiState(
                badgeType = StatusBadgeType.LOADING,
                badgeText = "Cargando",
                statusDetail = "Esperando companeon",
                isPlayEnabled = false
            )
            delay(300L)

            val addonUrl = WatchNextConfigReader.readConfig(
                context = this@OverlayActivity,
                fallbackTmdbKey = "",
                fallbackAddonUrl = tempAddonUrl
            ).addonUrl

            Log.d(TAG, "Disparando LaunchTest Naruto -> addonUrl=$addonUrl")

            val result = LaunchTest.runNarutoTest(addonBaseUrl = addonUrl)
            result
                .onSuccess { test ->
                    Log.d(
                        TAG,
                        "Overlay <- test=${test.title} mediaType=${test.mediaType} idUsed=${test.idUsed} count=${test.streams.size}"
                    )

                    if (test.streams.isEmpty()) {
                        _uiState.value = StreamUiState(
                            badgeType = StatusBadgeType.ERROR,
                            badgeText = "Error",
                            statusDetail = "LaunchTest sin streams (${test.idUsed}).",
                            isPlayEnabled = false
                        )
                        return@onSuccess
                    }

                    val resolved = ResolvedTitle(
                        tmdbId = "46260:1:1",
                        imdbId = "tt0409591",
                        mediaType = test.mediaType,
                        title = test.title
                    )
                    cacheStreams("test:naruto", resolved, test.streams)

                    val mapped = mapStreams(test.streams, test.mediaType)
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.READY,
                        badgeText = "Ready",
                        statusDetail = "LaunchTest Naruto: ${mapped.size} fuentes (${test.idUsed})",
                        sources = mapped,
                        selectedSourceId = mapped.first().id,
                        isPlayEnabled = true
                    )
                }
                .onFailure { err ->
                    Log.e(TAG, "Overlay FAIL -> ${err.message}", err)
                    _uiState.value = StreamUiState(
                        badgeType = StatusBadgeType.ERROR,
                        badgeText = "Error",
                        statusDetail = err.message ?: "Error en LaunchTest.",
                        isPlayEnabled = false
                    )
                }
        }
    }

    private fun cacheStreams(cacheKey: String, resolved: ResolvedTitle, fetched: List<AddonStream>) {
        synchronized(resolvedCache) {
            resolvedCache[cacheKey] = ResolvedCacheEntry(
                resolved = resolved,
                streams = fetched,
                cachedAtMs = System.currentTimeMillis()
            )
            while (resolvedCache.size > 64) {
                val eldestKey = resolvedCache.keys.firstOrNull() ?: break
                resolvedCache.remove(eldestKey)
            }
        }
    }

    private fun mapStreams(fetched: List<AddonStream>, mediaType: String): List<StreamSourceItem> {
        return fetched.mapIndexed { index, item ->
            StreamSourceItem(
                id = item.id.ifBlank { "stream-$index" },
                sourceName = "Addon Único",
                releaseTitle = item.title,
                quality = item.quality,
                sizeLabel = "Stream",
                audioLabel = mediaType.uppercase(),
                streamUrl = item.url
            )
        }
    }

    companion object {
        private const val TAG = "StreamNextAddon"
        const val EXTRA_SIMULATE_SEQUENCE = "com.streamnext.tv.EXTRA_SIMULATE_SEQUENCE"
        const val EXTRA_LAUNCH_TEST = "com.streamnext.tv.EXTRA_LAUNCH_TEST"

        private const val STREAM_CACHE_TTL_MS = 15 * 60_000L
        private val resolvedCache = LinkedHashMap<String, ResolvedCacheEntry>(64, 0.75f, true)
    }
}
