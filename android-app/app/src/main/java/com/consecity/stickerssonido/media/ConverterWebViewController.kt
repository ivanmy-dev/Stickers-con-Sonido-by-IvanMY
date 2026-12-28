package com.consecity.stickerssonido.media

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.consecity.stickerssonido.debug.AppErrorLog
import com.google.android.material.progressindicator.LinearProgressIndicator
import org.json.JSONObject
import java.util.Locale

/** Controla el navegador integrado de la pestaña Convertidor e intercepta descargas MP4/blob. */
class ConverterWebViewController(
    private val context: Context,
    private val webView: WebView,
    private val progressBar: LinearProgressIndicator,
    private val onHttpMp4Captured: (
        mp4Url: String,
        fallbackUrls: List<String>,
        userAgent: String,
        cookie: String,
        refererUrl: String,
        sourceUrl: String
    ) -> Unit,
    private val onBlobMp4Captured: (bytes: ByteArray, sourceUrl: String) -> Unit,
    private val onCaptureFailed: (reason: String) -> Unit
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingUrlToFill: String? = null
    private var currentConverterPageUrl: String = SITE_SSSINSTA
    private var initialized = false

    private val cleanUa: String by lazy {
        val def = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
        val ver = Regex("""Chrome/(\d+\.\d+\.\d+\.\d+)""").find(def)?.groupValues?.getOrNull(1) ?: "134.0.0.0"
        "Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$ver Mobile Safari/537.36"
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun ensureAttached() {
        if (initialized) return
        initialized = true

        configureWebViewSettings(webView)

        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun onBlobCaptured(dataUrl: String) {
                val comma = dataUrl.indexOf(',')
                if (comma <= 0) return
                val b64 = dataUrl.substring(comma + 1)
                val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
                if (bytes.size < 1024) return
                val src = pendingUrlToFill ?: "blob://video.mp4"
                mainHandler.post { onBlobMp4Captured(bytes, src) }
            }

            @JavascriptInterface
            fun onBlobError(msg: String) {
                AppErrorLog.e("ConverterBlob", "Error leyendo descarga blob: $msg")
                mainHandler.post {
                    Toast.makeText(context, "No se pudo leer descarga blob: $msg", Toast.LENGTH_SHORT).show()
                }
            }
        }, "ConverterBridge")

        webView.setDownloadListener { dlUrl, userAgent, _, mimeType, _ ->
            handleDownloadTrigger(dlUrl, userAgent, mimeType, fromDownloadListener = true)
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                progressBar.setProgressCompat(newProgress, true)
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val tempWv = WebView(context)
                configureWebViewSettings(tempWv)

                // Adjuntar brevemente al padre para que preserve Referer, cookies y dispare DownloadListener
                val parent = webView.parent as? ViewGroup
                val hiddenParams = FrameLayout.LayoutParams(1, 1)
                parent?.addView(tempWv, 0, hiddenParams)

                fun cleanupTemp() {
                    mainHandler.post {
                        runCatching {
                            tempWv.stopLoading()
                            parent?.removeView(tempWv)
                            tempWv.destroy()
                        }
                    }
                }

                mainHandler.postDelayed({ cleanupTemp() }, 12_000L)

                tempWv.setDownloadListener { dlUrl, ua, _, mime, _ ->
                    handleDownloadTrigger(dlUrl, ua, mime, fromDownloadListener = true)
                    cleanupTemp()
                }

                tempWv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                        val target = req?.url?.toString() ?: return true
                        if (isBlockedApkOrAd(target)) {
                            if (target.lowercase(Locale.ROOT).contains(".apk")) {
                                Toast.makeText(context, "Anuncio bloqueado (.apk). Elige el botón de Video MP4.", Toast.LENGTH_SHORT).show()
                            }
                            cleanupTemp()
                            return true
                        }
                        if (looksLikeDirectVideoEndpoint(target)) {
                            handleDownloadTrigger(target, cleanUa, "video/mp4", fromDownloadListener = false)
                            cleanupTemp()
                            return true
                        }
                        // Permitir que tempWv cargue la URL con su Referer original para ver si redirige o dispara DownloadListener
                        return false
                    }
                }

                transport.webView = tempWv
                resultMsg.sendToTarget()
                return true
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val target = request?.url?.toString() ?: return null
                // Si una petición de navegación directa (main frame) apunta a un token o CDN de video,
                // dejar que siga si no es main frame, o manejarlo en shouldOverrideUrlLoading.
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url?.toString() ?: return false
                if (isBlockedApkOrAd(target)) {
                    if (target.lowercase(Locale.ROOT).contains(".apk")) {
                        Toast.makeText(context, "Anuncio bloqueado (.apk). Elige el botón de Video MP4.", Toast.LENGTH_SHORT).show()
                    }
                    return true
                }
                if (request?.isForMainFrame == true && looksLikeDirectVideoEndpoint(target)) {
                    handleDownloadTrigger(target, cleanUa, "video/mp4", fromDownloadListener = false)
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!url.isNullOrBlank() && url != "about:blank" && !looksLikeDirectVideoEndpoint(url)) {
                    currentConverterPageUrl = url
                }
                val target = pendingUrlToFill
                if (!target.isNullOrBlank() && url != null && url != "about:blank") {
                    mainHandler.postDelayed({ fillLinkInPage(target, silent = true) }, 450L)
                    mainHandler.postDelayed({ fillLinkInPage(target, silent = true) }, 1400L)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    AppErrorLog.e(
                        "ConverterWV",
                        "Error web (${error?.errorCode}): ${error?.description} en ${request.url.toString().take(120)}"
                    )
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true) {
                    AppErrorLog.e(
                        "ConverterWV",
                        "HTTP ${errorResponse?.statusCode} en ${request.url.toString().take(120)}"
                    )
                }
            }
        }

        webView.loadUrl(SITE_SSSINSTA)
    }

    fun openForUrl(url: String?, preferredSite: String? = null) {
        ensureAttached()
        pendingUrlToFill = url
        val site = preferredSite ?: when {
            url != null && MediaSourceManager.isTikTokUrl(url) -> SITE_SSSTIK
            url != null && MediaSourceManager.isFacebookUrl(url) -> SITE_SAVEFROM
            else -> SITE_SSSINSTA
        }
        currentConverterPageUrl = site
        webView.loadUrl(site)
    }

    fun loadSite(siteUrl: String, urlToFill: String? = null) {
        ensureAttached()
        if (!urlToFill.isNullOrBlank()) {
            pendingUrlToFill = urlToFill
        }
        currentConverterPageUrl = siteUrl
        webView.loadUrl(siteUrl)
    }

    fun reload() {
        ensureAttached()
        webView.reload()
    }

    fun pasteUrl(url: String?) {
        ensureAttached()
        val u = url ?: pendingUrlToFill
        if (u.isNullOrBlank()) {
            Toast.makeText(context, "Pega primero un link en 'Crear sticker'", Toast.LENGTH_SHORT).show()
            return
        }
        pendingUrlToFill = u
        fillLinkInPage(u, silent = false)
    }

    private fun fillLinkInPage(url: String, silent: Boolean) {
        val js = """
            (function() {
              try {
                var inputs = Array.from(document.querySelectorAll('input'));
                var inp = inputs.find(function(el) {
                  var t = (el.type || '').toLowerCase();
                  if (t === 'hidden' || t === 'submit' || t === 'button' || t === 'checkbox') return false;
                  var r = el.getBoundingClientRect();
                  return r.width > 40 && r.height > 15;
                });
                if (!inp) return false;
                inp.focus();
                var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
                setter.call(inp, ${JSONObject.quote(url)});
                inp.dispatchEvent(new Event('input', { bubbles: true }));
                inp.dispatchEvent(new Event('change', { bubbles: true }));
                return true;
              } catch(_) {
                return false;
              }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js) { ok ->
            if (!silent && ok != "true") {
                Toast.makeText(context, "Enlace copiado al portapapeles: pégalo en el cuadro", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun configureWebViewSettings(wv: WebView) {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            loadWithOverviewMode = true
            useWideViewPort = true
            userAgentString = cleanUa
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            runCatching {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(wv.settings, emptySet())
            }
        }
    }

    private fun handleDownloadTrigger(
        dlUrl: String,
        userAgent: String?,
        mimeType: String?,
        fromDownloadListener: Boolean
    ) {
        if (isBlockedApkOrAd(dlUrl)) {
            Toast.makeText(context, "Anuncio bloqueado (.apk). Elige el botón de descargar Video MP4.", Toast.LENGTH_SHORT).show()
            return
        }

        if (dlUrl.startsWith("blob:", ignoreCase = true)) {
            captureBlobUrl(dlUrl)
            return
        }

        val mimeLower = mimeType?.lowercase(Locale.ROOT).orEmpty()
        if (mimeLower.startsWith("image/") && !dlUrl.lowercase(Locale.ROOT).contains(".mp4")) {
            Toast.makeText(context, "Eso es una imagen; elige el botón de descargar Video MP4.", Toast.LENGTH_SHORT).show()
            return
        }

        if (!fromDownloadListener && !looksLikeDirectVideoEndpoint(dlUrl) && !mimeLower.startsWith("video/")) {
            return
        }

        val cookie = runCatching { CookieManager.getInstance().getCookie(dlUrl) }.getOrNull().orEmpty()
        val src = pendingUrlToFill ?: dlUrl
        collectPageVideoCandidates { domCandidates ->
            val fallbacks = domCandidates.filter { it != dlUrl }
            AppErrorLog.i(
                "ConverterWV",
                "Descarga interceptada (dlListener=$fromDownloadListener, mime=$mimeLower, fallbacks=${fallbacks.size}): ${dlUrl.take(140)}"
            )
            onHttpMp4Captured(dlUrl, fallbacks, userAgent ?: cleanUa, cookie, currentConverterPageUrl, src)
        }
    }

    fun captureVisibleVideoFromPage() {
        ensureAttached()
        collectPageVideoCandidates { candidates ->
            AppErrorLog.i("ConverterWV", "Captura manual de página: candidatos=${candidates.size}")
            if (candidates.isEmpty()) {
                AppErrorLog.e("ConverterWV", "No se encontró ningún <video> ni enlace MP4 en ${currentConverterPageUrl.take(100)}")
                Toast.makeText(
                    context,
                    "Aún no aparece el video convertido. Pega el link, convierte y espera la vista previa.",
                    Toast.LENGTH_LONG
                ).show()
                return@collectPageVideoCandidates
            }
            val firstHttp = candidates.firstOrNull { !it.startsWith("blob:", ignoreCase = true) }
            if (firstHttp != null) {
                val rest = candidates.filter { it != firstHttp }
                val cookie = runCatching { CookieManager.getInstance().getCookie(firstHttp) }.getOrNull().orEmpty()
                val src = pendingUrlToFill ?: firstHttp
                onHttpMp4Captured(firstHttp, rest, cleanUa, cookie, currentConverterPageUrl, src)
            } else {
                captureBlobUrl(candidates.first())
            }
        }
    }

    fun captureBlobUrl(blobUrl: String) {
        val js = """
            (function() {
              try {
                fetch(${JSONObject.quote(blobUrl)})
                  .then(function(r) { return r.blob(); })
                  .then(function(b) {
                    var fr = new FileReader();
                    fr.onloadend = function() {
                      if (window.ConverterBridge && fr.result) {
                        window.ConverterBridge.onBlobCaptured(fr.result);
                      }
                    };
                    fr.readAsDataURL(b);
                  })
                  .catch(function(e) {
                    if (window.ConverterBridge) window.ConverterBridge.onBlobError(String(e));
                  });
              } catch(e) {
                if (window.ConverterBridge) window.ConverterBridge.onBlobError(String(e));
              }
            })();
        """.trimIndent()
        mainHandler.post { webView.evaluateJavascript(js, null) }
    }

    fun captureUrlsViaWebViewFetch(urls: List<String>) {
        val cleanList = urls
            .map { it.trim() }
            .filter { it.startsWith("http", ignoreCase = true) && !it.contains("api.sssgram.com/st-tik/token/", ignoreCase = true) }
            .distinct()
        if (cleanList.isEmpty()) {
            AppErrorLog.e("ConverterWV", "Sin URLs HTTP válidas para fetch en WebView")
            return
        }
        mainHandler.post { trySameOriginFetchAt(cleanList, 0, lastErr = null) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun trySameOriginFetchAt(urls: List<String>, idx: Int, lastErr: String?) {
        if (idx >= urls.size) {
            val errMsg = lastErr ?: "HTTP 403/404"
            AppErrorLog.e("ConverterWV", "Falló fetch mismo-origen en todos los candidatos: $errMsg")
            onCaptureFailed("Este convertidor devolvió un link bloqueado ($errMsg). Prueba otro arriba (SSSInsta, SaveClip, SSSTik o SaveFrom).")
            return
        }

        val targetUrl = urls[idx]
        val parsed = runCatching { Uri.parse(targetUrl) }.getOrNull()
        val baseOrigin = if (parsed?.scheme != null && parsed.host != null) {
            "${parsed.scheme}://${parsed.host}/"
        } else {
            currentConverterPageUrl
        }

        val parent = webView.parent as? ViewGroup
        val helperWv = WebView(context)
        configureWebViewSettings(helperWv)
        parent?.addView(helperWv, 0, FrameLayout.LayoutParams(1, 1))

        var finished = false
        val timeoutRunnable = Runnable {
            if (finished) return@Runnable
            finished = true
            cleanupHelperWebView(parent, helperWv)
            trySameOriginFetchAt(urls, idx + 1, "Timeout leyendo caché/video")
        }
        mainHandler.postDelayed(timeoutRunnable, 20_000L)

        helperWv.addJavascriptInterface(object {
            @JavascriptInterface
            fun onBlobCaptured(dataUrl: String) {
                if (finished) return
                finished = true
                mainHandler.removeCallbacks(timeoutRunnable)
                val comma = dataUrl.indexOf(',')
                val bytes = if (comma > 0) {
                    runCatching { Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT) }.getOrNull()
                } else null
                mainHandler.post {
                    cleanupHelperWebView(parent, helperWv)
                    if (bytes != null && bytes.size >= 1024) {
                        val src = pendingUrlToFill ?: targetUrl
                        onBlobMp4Captured(bytes, src)
                    } else {
                        trySameOriginFetchAt(urls, idx + 1, "Blob inválido o vacío")
                    }
                }
            }

            @JavascriptInterface
            fun onBlobError(msg: String) {
                if (finished) return
                finished = true
                mainHandler.removeCallbacks(timeoutRunnable)
                mainHandler.post {
                    cleanupHelperWebView(parent, helperWv)
                    AppErrorLog.i("ConverterWV", "Mismo-origen #$idx falló (${targetUrl.take(90)}): $msg")
                    trySameOriginFetchAt(urls, idx + 1, msg)
                }
            }
        }, "ConverterBridge")

        val html = """
            <!doctype html><html><body><script>
            (async function() {
              var attempts = [
                { cache: 'force-cache', credentials: 'omit', referrerPolicy: 'no-referrer' },
                { cache: 'default', credentials: 'omit', referrerPolicy: 'no-referrer' },
                { cache: 'default', credentials: 'omit' }
              ];
              var err = 'sin respuesta';
              for (var i = 0; i < attempts.length; i++) {
                try {
                  var res = await fetch(${JSONObject.quote(targetUrl)}, attempts[i]);
                  if (!res.ok) { err = 'HTTP ' + res.status; continue; }
                  var blob = await res.blob();
                  if (!blob || blob.size < 1024) { err = 'blob vacío'; continue; }
                  if (blob.size > 35 * 1024 * 1024) { err = 'video > 35MB'; continue; }
                  var fr = new FileReader();
                  fr.onloadend = function() {
                    if (window.ConverterBridge && fr.result) window.ConverterBridge.onBlobCaptured(fr.result);
                  };
                  fr.onerror = function() {
                    if (window.ConverterBridge) window.ConverterBridge.onBlobError('FileReader error');
                  };
                  fr.readAsDataURL(blob);
                  return;
                } catch (e) {
                  err = String(e);
                }
              }
              if (window.ConverterBridge) window.ConverterBridge.onBlobError(err);
            })();
            </script></body></html>
        """.trimIndent()

        helperWv.loadDataWithBaseURL(baseOrigin, html, "text/html", "utf-8", null)
    }

    private fun cleanupHelperWebView(parent: ViewGroup?, helperWv: WebView) {
        runCatching {
            helperWv.stopLoading()
            parent?.removeView(helperWv)
            helperWv.destroy()
        }
    }

    private fun collectPageVideoCandidates(onResult: (List<String>) -> Unit) {
        val js = """
            (function() {
              try {
                var out = [];
                var seen = Object.create(null);
                function add(u) {
                  if (!u || typeof u !== 'string') return;
                  var s = u.trim();
                  if (!s || s === 'about:blank' || s.startsWith('javascript:') || s.startsWith('data:')) return;
                  var l = s.toLowerCase();
                  if (l.indexOf('.apk') !== -1 || l.indexOf('api.sssgram.com/st-tik/token/') !== -1) return;
                  if (/\.(jpg|jpeg|png|webp|svg|gif|css|js)(\?|$)/i.test(s)) return;
                  if (!seen[s]) { seen[s] = true; out.push(s); }
                }
                document.querySelectorAll('video').forEach(function(v) {
                  add(v.currentSrc);
                  add(v.src);
                  v.querySelectorAll('source').forEach(function(srcEl) { add(srcEl.src); });
                });
                if (window.performance && performance.getEntriesByType) {
                  performance.getEntriesByType('resource').forEach(function(r) {
                    var n = r && r.name ? r.name : '';
                    var l = n.toLowerCase();
                    if (r.initiatorType === 'video' || l.indexOf('.mp4') !== -1 ||
                        l.indexOf('cdninstagram') !== -1 || l.indexOf('fbcdn') !== -1 ||
                        l.indexOf('tiktokcdn') !== -1 || l.indexOf('rapidcdn') !== -1 ||
                        l.indexOf('snapcdn') !== -1 || l.indexOf('tikcdn') !== -1 ||
                        l.indexOf('byteoversea') !== -1 || l.indexOf('muscdn') !== -1 ||
                        (l.indexOf('sssgram') !== -1 && l.indexOf('/st-tik/token/') === -1) ||
                        (l.indexOf('proxy') !== -1 && l.indexOf('video') !== -1)) {
                      add(n);
                    }
                  });
                }
                document.querySelectorAll('a[href]').forEach(function(a) {
                  var h = a.href || '';
                  var l = h.toLowerCase();
                  if (l.indexOf('.mp4') !== -1 || l.indexOf('cdninstagram') !== -1 ||
                      l.indexOf('fbcdn') !== -1 || l.indexOf('tiktokcdn') !== -1 ||
                      l.indexOf('rapidcdn') !== -1 || l.indexOf('snapcdn') !== -1 ||
                      l.indexOf('tikcdn') !== -1 || l.indexOf('dl.php') !== -1) {
                    add(h);
                  }
                });
                return JSON.stringify(out);
              } catch(_) {
                return '[]';
              }
            })();
        """.trimIndent()
        mainHandler.post {
            webView.evaluateJavascript(js) { raw ->
                val list = mutableListOf<String>()
                runCatching {
                    val decoded = org.json.JSONTokener(raw ?: "[]").nextValue()
                    val jsonStr = decoded as? String ?: raw ?: "[]"
                    val arr = org.json.JSONArray(jsonStr)
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i).trim()
                        if (item.isNotBlank()) list.add(item)
                    }
                }
                onResult(list)
            }
        }
    }

    private fun isBlockedApkOrAd(url: String): Boolean {
        val l = url.lowercase(Locale.ROOT)
        if (l.contains(".apk") || l.contains("snaptube") || l.contains("installer")) return true
        return AD_HOSTS.any { l.contains(it) }
    }

    private fun looksLikeDirectVideoEndpoint(url: String): Boolean {
        val l = url.lowercase(Locale.ROOT)
        if (l.startsWith("blob:")) return true
        if (l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") || l.endsWith(".webp")) return false
        return l.contains(".mp4") ||
            l.contains("api.sssgram.com") ||
            l.contains("/st-tik/token/") ||
            l.contains("snapcdn") ||
            l.contains("tikcdn") ||
            l.contains("rapidcdn") ||
            l.contains("cdninstagram") ||
            l.contains("fbcdn") ||
            l.contains("dl.php") ||
            l.contains("get?token=") ||
            l.contains("/download?")
    }

    companion object {
        const val SITE_SSSINSTA = "https://sssinstagram.com/es"
        const val SITE_SAVECLIP = "https://saveclip.app/es8/download-video-instagram"
        const val SITE_SSSTIK = "https://www.sssstik.com/es/"
        const val SITE_SAVEFROM = "https://en1.savefrom.net/download-from-facebook"

        private val AD_HOSTS = listOf(
            "doubleclick", "googlesyndication", "googleadservices", "popads", "popcash",
            "propellerads", "adsterra", "exoclick", "juicyads", "tsyndicate", "onclick",
            "trafficjunky", "hilltopads", "monetag"
        )
    }
}
