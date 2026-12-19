package com.streamnext.tv.ui

import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.streamnext.tv.data.LaunchTest
import com.streamnext.tv.data.WatchNextConfigReader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class TestOverlayActivity : FragmentActivity() {

    private val tempAddonUrl = "https://addon-unico-ejemplo.local"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Reutiliza o clona tu vista actual para probar la secuencia sin tocar LegacyOverlayActivity
        lifecycleScope.launch {
            runNarutoSequence(intent)
        }
    }

    private suspend fun runNarutoSequence(intent: Intent?) {
        val simulate = intent?.getBooleanExtra(OverlayActivity.EXTRA_SIMULATE_SEQUENCE, false) == true
        val target = intent?.getStringExtra(OverlayActivity.EXTRA_LAUNCH_TEST).orEmpty()

        if (!simulate || !target.equals("naruto", ignoreCase = true)) {
            finish()
            return
        }

        delay(300L)
        val addonUrl = WatchNextConfigReader.readConfig(
            context = this,
            fallbackTmdbKey = "",
            fallbackAddonUrl = tempAddonUrl
        ).addonUrl

        val result = LaunchTest.runNarutoTest(addonBaseUrl = addonUrl)
        result.onSuccess { /* conecta aquí tu renderizado o PlayerActivity */ }
            .onFailure { /* muestra el error aislado del addon */ }
    }
}
```[span_2](start_span)[span_2](end_span)

### Qué revisar al revertir después
* Borra `TestOverlayActivity.kt` y su `<activity>` en `AndroidManifest.xml`.
* Quita el disparo condicional del Launcher (o envuélvelo en `if (BuildConfig.DEBUG)` desde el inicio para no tener que limpiarlo a mano).
* Deja `LegacyOverlayActivity` (o el commit original) intacto hasta que el pipeline real con **Next Companion** vuelva a ser tu referencia.

¿Quieres que el Launcher decida entre el overlay normal y el de prueba con un flag en `BuildConfig` o con un intent explícito?
