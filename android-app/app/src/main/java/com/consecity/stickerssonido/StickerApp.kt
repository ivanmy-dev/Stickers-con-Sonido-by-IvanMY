package com.consecity.stickerssonido

import android.app.Application
import android.util.Log
import com.consecity.stickerssonido.debug.AppErrorLog
import com.consecity.stickerssonido.debug.ErrorReporter
import com.consecity.stickerssonido.i18n.AppLocaleManager
import com.consecity.stickerssonido.media.TempWorkDir
import com.consecity.stickerssonido.update.AppUpdater
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Inicializa yt-dlp y FFmpeg en segundo plano y limpia el caché previo. */
class StickerApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var enginesReady: Boolean = false
        private set

    @Volatile
    var initError: String? = null
        private set

    override fun onCreate() {
        super.onCreate()
        AppLocaleManager.applySavedLocale(this)
        TempWorkDir.purgeAll(this)
        AppUpdater.purgeCachedUpdates(this)
        ErrorReporter.init(this)

        appScope.launch {
            try {
                YoutubeDL.getInstance().init(this@StickerApp)
                FFmpeg.getInstance().init(this@StickerApp)
                enginesReady = true
                Log.i(TAG, "Motores YoutubeDL y FFmpeg inicializados")

                // Dejar libre la red/CPU al arrancar para que WhatsApp Web cargue rápido; actualizar yt-dlp después.
                delay(12_000L)
                runCatching {
                    val status = YoutubeDL.getInstance().updateYoutubeDL(
                        this@StickerApp,
                        YoutubeDL.UpdateChannel.STABLE
                    )
                    Log.i(TAG, "Auto-actualización yt-dlp: $status")
                }.onFailure {
                    Log.w(TAG, "No se pudo auto-actualizar yt-dlp: ${it.message}")
                }
            } catch (e: Throwable) {
                initError = e.message ?: e.toString()
                AppErrorLog.e(TAG, "Error inicializando YoutubeDL/FFmpeg", e)
                Log.e(TAG, "Error inicializando YoutubeDL/FFmpeg", e)
            }
        }
    }

    companion object {
        private const val TAG = "StickerApp"
    }
}
