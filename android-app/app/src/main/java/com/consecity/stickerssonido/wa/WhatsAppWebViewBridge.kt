package com.consecity.stickerssonido.wa

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.consecity.stickerssonido.BuildConfig
import com.consecity.stickerssonido.debug.AppErrorLog
import com.consecity.stickerssonido.sticker.StickerResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class WaConnectionState(
    val isReady: Boolean = false,
    val statusText: String = "Cargando...",
    val needsPairing: Boolean = false,
    val progress: Int = 5
)

/** Ejecuta WhatsApp Web en un WebView con sesión persistente para vincular y enviar stickers con audio. */
class WhatsAppWebViewBridge(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingPublish = ConcurrentHashMap<String, CompletableDeferred<Result<String>>>()
    private val pendingPairing = ConcurrentHashMap<String, CompletableDeferred<Result<String>>>()
    private val progressCallbacks = ConcurrentHashMap<String, (String) -> Unit>()

    private val _connectionState = MutableStateFlow(WaConnectionState())
    val connectionState: StateFlow<WaConnectionState> = _connectionState

    private var attachedWebView: WebView? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var pendingNetworkRecovery: Boolean = false
    private var mainFrameErrorRetries: Int = 0
    private var moduleRecoveryReloads: Int = 0
    private var lastLoggedMainFrameError: String? = null
    private val loggedConsoleIssues = LinkedHashSet<String>()
    private var hadLoadOrModuleError: Boolean = false
    private var hasReachedReadyInLoad: Boolean = false
    private var pendingModuleReloadRunnable: Runnable? = null

    private fun cancelPendingModuleReload() {
        pendingModuleReloadRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingModuleReloadRunnable = null
    }

    private fun recordConsoleInfoOnce(key: String, line: Int, message: String) {
        if (loggedConsoleIssues.contains(key)) return
        if (loggedConsoleIssues.size >= 40) {
            loggedConsoleIssues.clear()
        }
        loggedConsoleIssues.add(key)
        AppErrorLog.i("WAConsole", "L$line: ${message.take(160)}")
    }

    fun hadRecentLoadIssue(): Boolean = hadLoadOrModuleError

    private fun isNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun registerNetworkMonitor() {
        if (networkCallback != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                mainHandler.post {
                    val wv = attachedWebView ?: return@post
                    if (pendingNetworkRecovery && !_connectionState.value.isReady) {
                        pendingNetworkRecovery = false
                        mainFrameErrorRetries = 0
                        _connectionState.value = WaConnectionState(
                            isReady = false,
                            statusText = "Red restaurada, reconectando WhatsApp...",
                            needsPairing = false,
                            progress = 15
                        )
                        wv.loadUrl(WA_URL)
                    }
                }
            }

            override fun onLost(network: Network) {
                mainHandler.post {
                    if (!_connectionState.value.isReady && !isNetworkAvailable()) {
                        pendingNetworkRecovery = true
                        _connectionState.value = _connectionState.value.copy(
                            isReady = false,
                            statusText = "Sin conexión a internet",
                            needsPairing = false,
                            progress = 0
                        )
                    }
                }
            }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        }.onFailure { Log.w(TAG, "registerDefaultNetworkCallback failed", it) }
    }

    fun detach() {
        cancelPendingModuleReload()
        networkCallback?.let { cb ->
            runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            }
        }
        networkCallback = null
        attachedWebView = null
    }

    private val bridgeScript: String by lazy {
        context.assets.open("wa_bridge.js").bufferedReader().use { it.readText() }
    }

    private fun buildMatchedDesktopUserAgent(): Pair<String, String> {
        val defaultUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
        val match = Regex("""Chrome/(\d+\.\d+\.\d+\.\d+)""").find(defaultUa)
        val fullVer = match?.groupValues?.getOrNull(1) ?: "133.0.0.0"
        val majorVer = fullVer.substringBefore('.').ifBlank { "133" }
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$fullVer Safari/537.36"
        return ua to majorVer
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    fun attachWebView(webView: WebView) {
        attachedWebView = webView
        registerNetworkMonitor()
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE)) {
            runCatching {
                val swSettings = ServiceWorkerControllerCompat.getInstance().serviceWorkerWebSettings
                swSettings.allowContentAccess = true
                swSettings.allowFileAccess = true
                swSettings.blockNetworkLoads = false
                swSettings.cacheMode = WebSettings.LOAD_DEFAULT
            }.onFailure { Log.w(TAG, "ServiceWorker settings error", it) }
        }

        val (desktopUa, majorVer) = buildMatchedDesktopUserAgent()
        val fullVer = Regex("""Chrome/(\d+\.\d+\.\d+\.\d+)""").find(desktopUa)?.groupValues?.getOrNull(1)
            ?: "$majorVer.0.0.0"

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            loadsImagesAutomatically = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = desktopUa
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            runCatching {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webView.settings, emptySet())
            }.onFailure { Log.w(TAG, "setRequestedWithHeaderOriginAllowList failed", it) }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            runCatching {
                val brands = listOf(
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Chromium").setMajorVersion(majorVer).setFullVersion(fullVer).build(),
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Google Chrome").setMajorVersion(majorVer).setFullVersion(fullVer).build(),
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Not_A Brand").setMajorVersion("24").setFullVersion("24.0.0.0").build()
                )
                val meta = UserAgentMetadata.Builder()
                    .setBrandVersionList(brands)
                    .setFullVersion(fullVer)
                    .setPlatform("Windows")
                    .setPlatformVersion("15.0.0")
                    .setArchitecture("x86")
                    .setModel("")
                    .setMobile(false)
                    .setBitness(64)
                    .setWow64(false)
                    .build()
                WebSettingsCompat.setUserAgentMetadata(webView.settings, meta)
            }.onFailure { Log.w(TAG, "setUserAgentMetadata failed", it) }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val spoofScript = """
                (() => {
                  try {
                    Object.defineProperty(navigator, 'platform', { get: () => 'Win32', configurable: true });
                    Object.defineProperty(navigator, 'vendor', { get: () => 'Google Inc.', configurable: true });
                    if ('userAgentData' in navigator) {
                      const uaData = {
                        brands: [
                          { brand: 'Chromium', version: '$majorVer' },
                          { brand: 'Google Chrome', version: '$majorVer' },
                          { brand: 'Not_A Brand', version: '24' }
                        ],
                        mobile: false,
                        platform: 'Windows',
                        getHighEntropyValues: async () => ({
                          architecture: 'x86',
                          bitness: '64',
                          model: '',
                          platform: 'Windows',
                          platformVersion: '15.0.0',
                          uaFullVersion: '$majorVer.0.0.0',
                          fullVersionList: [
                            { brand: 'Chromium', version: '$majorVer.0.0.0' },
                            { brand: 'Google Chrome', version: '$majorVer.0.0.0' }
                          ]
                        })
                      };
                      Object.defineProperty(navigator, 'userAgentData', { get: () => uaData, configurable: true });
                    }
                  } catch (_) {}
                })();
            """.trimIndent()
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(webView, spoofScript, setOf("https://web.whatsapp.com"))
            }
        }

        webView.addJavascriptInterface(JsBridge(), "AndroidWA")
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                val cur = _connectionState.value
                if (!cur.isReady && !cur.needsPairing) {
                    val mapped = (5 + (newProgress * 0.60f).toInt()).coerceIn(5, 65)
                    if (mapped > cur.progress) {
                        _connectionState.value = cur.copy(progress = mapped)
                    }
                }
                if (newProgress >= 75 && view?.url?.startsWith(WA_URL) == true) {
                    view.evaluateJavascript(bridgeScript, null)
                }
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.grant(request.resources)
            }

            override fun onConsoleMessage(cmMsg: ConsoleMessage?): Boolean {
                if (cmMsg != null && cmMsg.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    val m = cmMsg.message().orEmpty()
                    Log.w(TAG, "WA Console [${cmMsg.lineNumber()}]: $m")
                    val noisyCsp = m.contains("Content Security Policy", ignoreCase = true) ||
                        m.contains("Permissions policy violation", ignoreCase = true) ||
                        m.contains("storage bucket persistence", ignoreCase = true) ||
                        m.contains("Subsequent non-fatal", ignoreCase = true)
                    val isUnresolvedBoot = m.contains("with unresolved dependencies", ignoreCase = true)
                    if (isUnresolvedBoot) {
                        val isCoreModule = m.contains("WAWebChatCollection", ignoreCase = true) ||
                            m.contains("WAWebUserPrefsMeUser", ignoreCase = true)
                        if (isCoreModule && !_connectionState.value.isReady && !hasReachedReadyInLoad) {
                            hadLoadOrModuleError = true
                            if (moduleRecoveryReloads < 1 && pendingModuleReloadRunnable == null) {
                                moduleRecoveryReloads++
                                val reloadTask = Runnable {
                                    pendingModuleReloadRunnable = null
                                    val wv = attachedWebView
                                    val cur = _connectionState.value
                                    if (wv != null && !cur.isReady && !hasReachedReadyInLoad &&
                                        !cur.needsPairing && isNetworkAvailable()) {
                                        _connectionState.value = WaConnectionState(
                                            isReady = false,
                                            statusText = "Cargando...",
                                            needsPairing = false,
                                            progress = 20
                                        )
                                        wv.loadUrl(WA_URL)
                                    }
                                }
                                pendingModuleReloadRunnable = reloadTask
                                mainHandler.postDelayed(reloadTask, 8000L)
                            }
                        }
                        val normalizedKey = "unresolved:" + m
                            .replace("ErrorUtils caught an error:", "")
                            .replace(Regex("\\s+"), " ")
                            .trim()
                            .take(90)
                        recordConsoleInfoOnce(normalizedKey, cmMsg.lineNumber(), m)
                    } else if (!noisyCsp) {
                        if (m.contains("WorkerGlobalScope", ignoreCase = true) ||
                            m.contains("importScripts", ignoreCase = true) ||
                            m.contains("Minified invariant", ignoreCase = true)) {
                            AppErrorLog.e("WAConsole", "L${cmMsg.lineNumber()}: ${m.take(200)}")
                        } else {
                            val normalizedKey = m.replace(Regex("\\s+"), " ").trim().take(90)
                            recordConsoleInfoOnce(normalizedKey, cmMsg.lineNumber(), m)
                        }
                    }
                }
                return super.onConsoleMessage(cmMsg)
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    hadLoadOrModuleError = true
                    val code = error?.errorCode ?: 0
                    val desc = error?.description?.toString().orEmpty()
                    val msg = "Error mainFrame ($code): $desc"
                    if (msg != lastLoggedMainFrameError) {
                        lastLoggedMainFrameError = msg
                        AppErrorLog.e("WAWebView", msg)
                    }
                    val online = isNetworkAvailable()
                    if (!online) {
                        pendingNetworkRecovery = true
                        if (!_connectionState.value.isReady) {
                            _connectionState.value = WaConnectionState(
                                isReady = false,
                                statusText = "Sin conexión a internet",
                                needsPairing = false,
                                progress = 0
                            )
                        }
                        return
                    }
                    pendingNetworkRecovery = true
                    if (mainFrameErrorRetries < 3) {
                        mainFrameErrorRetries++
                        val delayMs = mainFrameErrorRetries * 2500L
                        mainHandler.postDelayed({
                            if (!_connectionState.value.isReady && isNetworkAvailable()) {
                                view?.loadUrl(WA_URL)
                            }
                        }, delayMs)
                    } else if (!_connectionState.value.isReady) {
                        _connectionState.value = WaConnectionState(
                            isReady = false,
                            statusText = "Sin conexión a internet",
                            needsPairing = false,
                            progress = 0
                        )
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                if (url != null && url.startsWith(WA_URL)) {
                    mainFrameErrorRetries = 0
                    lastLoggedMainFrameError = null
                    view?.evaluateJavascript(bridgeScript, null)
                }
            }
        }

        if (webView.url.isNullOrBlank()) {
            webView.loadUrl(WA_URL)
        }
    }

    fun onHostResume(webView: WebView) {
        mainHandler.post {
            webView.onResume()
            webView.resumeTimers()
            if (webView.url?.startsWith(WA_URL) == true) {
                webView.evaluateJavascript(bridgeScript, null)
            }
        }
    }

    suspend fun requestPairingCode(webView: WebView, phoneNumber: String): Result<String> {
        val reqId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Result<String>>()
        pendingPairing[reqId] = deferred

        val jsCall = buildString {
            append("(function(){")
            append("var tries=0;")
            append("function go(){")
            append("if(window.WAASAndroid){")
            append("window.WAASAndroid.requestPairingCode(")
            append(JSONObject.quote(reqId)).append(',')
            append(JSONObject.quote(phoneNumber))
            append(");return;}")
            append("if(++tries<60){setTimeout(go,300);return;}")
            append("window.AndroidWA.onPairingResult(")
            append(JSONObject.quote(reqId))
            append(",false,'WhatsApp Web tardó demasiado en cargar. Toca Reintentar conexión.');")
            append("}")
            append("go();})();")
        }

        mainHandler.post {
            if (webView.url.isNullOrBlank()) {
                webView.loadUrl(WA_URL)
            } else if (webView.url?.startsWith(WA_URL) == true) {
                webView.evaluateJavascript(bridgeScript, null)
            }
            webView.evaluateJavascript(jsCall, null)
        }

        return try {
            deferred.await()
        } finally {
            pendingPairing.remove(reqId)
        }
    }

    suspend fun publishSticker(
        webView: WebView,
        sticker: StickerResult,
        targetMode: String = "propio",
        onProgress: (String) -> Unit
    ): Result<String> {
        val reqId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Result<String>>()
        pendingPublish[reqId] = deferred
        progressCallbacks[reqId] = onProgress

        val webpB64 = Base64.encodeToString(sticker.webpBytes, Base64.NO_WRAP)
        val oggB64 = Base64.encodeToString(sticker.oggBytes, Base64.NO_WRAP)

        val jsCall = buildString {
            append("(function(){")
            append("if(!window.WAASAndroid){")
            append("window.AndroidWA.onPublishResult(")
            append(JSONObject.quote(reqId))
            append(",false,'WhatsApp aún está cargando. Espera unos segundos.');")
            append("return;}")
            append("window.WAASAndroid.publishFromBase64(")
            append(JSONObject.quote(reqId)).append(',')
            append(JSONObject.quote(webpB64)).append(',')
            append(JSONObject.quote(oggB64)).append(',')
            append(sticker.side).append(',')
            append(sticker.isAnimated).append(',')
            append(sticker.secondsAudio).append(',')
            append(JSONObject.quote(targetMode))
            append(");})();")
        }

        mainHandler.post {
            webView.evaluateJavascript(jsCall, null)
        }

        return try {
            deferred.await()
        } finally {
            pendingPublish.remove(reqId)
            progressCallbacks.remove(reqId)
        }
    }

    fun reload(webView: WebView) {
        cancelPendingModuleReload()
        hasReachedReadyInLoad = false
        mainFrameErrorRetries = 0
        moduleRecoveryReloads = 0
        pendingNetworkRecovery = false
        lastLoggedMainFrameError = null
        loggedConsoleIssues.clear()
        _connectionState.value = WaConnectionState(false, "Cargando...", needsPairing = false, progress = 8)
        mainHandler.post { webView.loadUrl(WA_URL) }
    }

    fun clearSession(webView: WebView) {
        cancelPendingModuleReload()
        hasReachedReadyInLoad = false
        mainHandler.post {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            webView.clearCache(true)
            webView.clearHistory()
            android.webkit.WebStorage.getInstance().deleteAllData()
            _connectionState.value = WaConnectionState(false, "WhatsApp sin vincular", needsPairing = true, progress = 100)
            webView.loadUrl(WA_URL)
        }
    }

    private inner class JsBridge {
        @JavascriptInterface
        fun onWaStatus(ready: Boolean, detail: String, needsPairing: Boolean, progressPct: Int) {
            val prev = _connectionState.value
            if (ready) {
                cancelPendingModuleReload()
                hasReachedReadyInLoad = true
                hadLoadOrModuleError = false
                pendingNetworkRecovery = false
                mainFrameErrorRetries = 0
                moduleRecoveryReloads = 0
            } else if (needsPairing) {
                cancelPendingModuleReload()
            }
            val pct = when {
                ready || needsPairing -> 100
                else -> maxOf(prev.progress, progressPct.coerceIn(0, 99))
            }
            _connectionState.value = WaConnectionState(ready, detail, needsPairing, pct)
        }

        @JavascriptInterface
        fun onPairingResult(reqId: String, ok: Boolean, codeOrError: String) {
            val d = pendingPairing.remove(reqId) ?: return
            if (ok) {
                d.complete(Result.success(codeOrError))
            } else {
                d.complete(Result.failure(IllegalStateException(codeOrError)))
            }
        }

        @JavascriptInterface
        fun onPublishProgress(reqId: String, message: String) {
            progressCallbacks[reqId]?.let { cb ->
                mainHandler.post { cb(message) }
            }
        }

        @JavascriptInterface
        fun onPublishResult(reqId: String, ok: Boolean, message: String) {
            val d = pendingPublish.remove(reqId) ?: return
            if (ok) {
                d.complete(Result.success(message))
            } else {
                d.complete(Result.failure(IllegalStateException(message)))
            }
        }
    }

    companion object {
        private const val TAG = "WAWebViewBridge"
        const val WA_URL = "https://web.whatsapp.com/"
    }
}
