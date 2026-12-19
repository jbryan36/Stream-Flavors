package com.streamnext.tv.ui

import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.streamnext.tv.data.LaunchTest
import com.streamnext.tv.data.WatchNextConfigReader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class OverlayActivity : FragmentActivity() {

    private val tempAddonUrl = "https://addon-unico-ejemplo.local"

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

            delay(300L)
            val addonUrl = WatchNextConfigReader.readConfig(
                context = this@OverlayActivity,
                fallbackTmdbKey = "",
                fallbackAddonUrl = tempAddonUrl
            ).addonUrl

            val result = LaunchTest.runNarutoTest(addonBaseUrl = addonUrl)
            result.onSuccess {
                // Conecta aquí tu renderizado o disparo a PlayerActivity
            }.onFailure {
                // Muestra el error aislado de LaunchTest
            }
        }
    }

    companion object {
        const val EXTRA_SIMULATE_SEQUENCE = "com.streamnext.tv.EXTRA_SIMULATE_SEQUENCE"
        const val EXTRA_LAUNCH_TEST = "com.streamnext.tv.EXTRA_LAUNCH_TEST"
    }
    private val _uiState = MutableStateFlow(StreamUiState())
val uiState: StateFlow<StreamUiState> = _uiState

private data class ResolvedCacheEntry(
    val resolved: ResolvedTitle,
    val streams: List<AddonStream>,
    val cachedAtMs: Long
)

companion object {
    const val EXTRA_SIMULATE_SEQUENCE = "com.streamnext.tv.EXTRA_SIMULATE_SEQUENCE"
    const val EXTRA_LAUNCH_TEST = "com.streamnext.tv.EXTRA_LAUNCH_TEST"

    private const val STREAM_CACHE_TTL_MS = 15 * 60_000L
    private val resolvedCache = LinkedHashMap<String, ResolvedCacheEntry>(64, 0.75f, true)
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
}
