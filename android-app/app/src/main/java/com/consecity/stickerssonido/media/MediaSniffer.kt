package com.consecity.stickerssonido.media

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Sniffer en WebView oculto para extraer URLs MP4 directas desde respuestas de red. */
object MediaSniffer {

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    private val JSON_VIDEO_PATTERNS = listOf(
        Regex(""""browser_native_hd_url"\s*:\s*"([^"]+)""""),
        Regex(""""browser_native_sd_url"\s*:\s*"([^"]+)""""),
        Regex(""""playable_url_quality_hd"\s*:\s*"([^"]+)""""),
        Regex(""""playable_url"\s*:\s*"([^"]+)""""),
        Regex(""""video_url"\s*:\s*"([^"]+)""""),
        Regex(""""contentUrl"\s*:\s*"([^"]+)""""),
        Regex("""property=["']og:video(?::secure_url)?["']\s+content=["']([^"']+)["']"""),
        Regex("""https?:\\?/\\?/[^"'\s\\<>]+\.mp4[^"'\s\\<>]*""")
    )

    private val HOOK_JS = """
        (function() {
          if (window.__ivanSnifferInstalled) return;
          window.__ivanSnifferInstalled = true;

          function reportText(txt) {
            try {
              if (!txt || typeof txt !== 'string') return;
              if (txt.indexOf('video_url') !== -1 || txt.indexOf('video_versions') !== -1 ||
                  txt.indexOf('playable_url') !== -1 || txt.indexOf('browser_native') !== -1 ||
                  txt.indexOf('.mp4') !== -1) {
                if (window.IvanSniffer && window.IvanSniffer.onPayload) {
                  window.IvanSniffer.onPayload(txt.slice(0, 120000));
                }
              }
            } catch(_) {}
          }

          var origFetch = window.fetch;
          if (origFetch) {
            window.fetch = function() {
              return origFetch.apply(this, arguments).then(function(resp) {
                try {
                  resp.clone().text().then(reportText).catch(function(){});
                } catch(_) {}
                return resp;
              });
            };
          }

          var origSend = XMLHttpRequest.prototype.send;
          XMLHttpRequest.prototype.send = function() {
            this.addEventListener('load', function() {
              try {
                if (typeof this.responseText === 'string') reportText(this.responseText);
              } catch(_) {}
            });
            return origSend.apply(this, arguments);
          };
        })();
    """.trimIndent()

    fun resolveRedirects(url: String): String {
        var current = url
        repeat(5) {
            val conn = runCatching {
                (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("User-Agent", DESKTOP_UA)
                }
            }.getOrNull() ?: return current
            try {
                val code = conn.responseCode
                val loc = conn.getHeaderField("Location")
                if (code in 300..399 && !loc.isNullOrBlank()) {
                    current = URL(URL(current), loc).toString()
                } else {
                    return current
                }
            } finally {
                conn.disconnect()
            }
        }
        return current
    }

    fun tryDirectFacebookFetch(rawUrl: String): InstagramMp4Result? {
        val resolved = resolveRedirects(rawUrl)
        val targets = listOf(resolved, resolved.replace("www.facebook.com", "m.facebook.com"))
        for (t in targets.distinct()) {
            val html = httpGet(t, mapOf(
                "User-Agent" to DESKTOP_UA,
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8"
            )) ?: continue
            val mp4 = extractVideoUrl(html) ?: continue
            return InstagramMp4Result(
                mp4Url = mp4,
                title = "Video de Facebook",
                thumbnailUrl = null,
                headers = mapOf("User-Agent" to DESKTOP_UA, "Referer" to "https://www.facebook.com/")
            )
        }
        return null
    }

    fun extractVideoUrl(raw: String): String? {
        for (rx in JSON_VIDEO_PATTERNS) {
            val m = rx.find(raw) ?: continue
            val candidate = InstagramExtractor.unescapeUrl(m.groupValues.getOrElse(1) { m.value })
            if (isDirectVideoUrl(candidate)) return candidate
        }
        // También buscar objetos {"url":"https://..."} dentro de video_versions
        val vvIdx = raw.indexOf("video_versions")
        if (vvIdx != -1) {
            val slice = raw.substring(vvIdx, (vvIdx + 4000).coerceAtMost(raw.length))
            val uMatch = Regex(""""url"\s*:\s*"([^"]+)"""").find(slice)
            if (uMatch != null) {
                val candidate = InstagramExtractor.unescapeUrl(uMatch.groupValues[1])
                if (isDirectVideoUrl(candidate)) return candidate
            }
        }
        return null
    }

    private fun isDirectVideoUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return false
        if (lower.startsWith("blob:")) return false
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")) return false
        if (lower.contains("bytestart=") || lower.contains("byteend=")) return false // fragmento DASH parcial, preferimos URL completa
        return lower.contains(".mp4") || lower.contains("cdninstagram") || lower.contains("fbcdn")
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniffWithAttachedWebView(
        webView: WebView,
        urlsToTry: List<String>,
        titleLabel: String,
        referer: String
    ): InstagramMp4Result? = withTimeoutOrNull(14_000L) {
        val deferred = CompletableDeferred<InstagramMp4Result?>()
        val handler = Handler(Looper.getMainLooper())
        val done = AtomicBoolean(false)

        fun completeWith(res: InstagramMp4Result?) {
            if (!done.compareAndSet(false, true)) return
            handler.post {
                runCatching {
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                }
            }
            deferred.complete(res)
        }

        handler.post {
            runCatching {
                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    userAgentString = MOBILE_UA
                    cacheMode = WebSettings.LOAD_NO_CACHE
                }
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    runCatching {
                        WebViewCompat.addDocumentStartJavaScript(
                            webView,
                            HOOK_JS,
                            setOf("https://www.instagram.com", "https://m.facebook.com", "https://www.facebook.com")
                        )
                    }
                }
                webView.removeJavascriptInterface("IvanSniffer")
                webView.addJavascriptInterface(object {
                    @JavascriptInterface
                    fun onPayload(payload: String) {
                        val mp4 = extractVideoUrl(payload)
                        if (mp4 != null) {
                            completeWith(
                                InstagramMp4Result(
                                    mp4Url = mp4,
                                    title = titleLabel,
                                    thumbnailUrl = null,
                                    headers = mapOf("User-Agent" to MOBILE_UA, "Referer" to referer)
                                )
                            )
                        }
                    }
                }, "IvanSniffer")

                webView.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val u = request?.url?.toString() ?: return null
                        if (isDirectVideoUrl(u) && u.lowercase(Locale.ROOT).contains(".mp4")) {
                            completeWith(
                                InstagramMp4Result(
                                    mp4Url = u,
                                    title = titleLabel,
                                    thumbnailUrl = null,
                                    headers = mapOf("User-Agent" to MOBILE_UA, "Referer" to referer)
                                )
                            )
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (done.get() || url == "about:blank") return
                        view?.evaluateJavascript(HOOK_JS, null)
                        val poll = """
                            (function() {
                              try {
                                var v = document.querySelector('video');
                                if (v) {
                                  var s = v.currentSrc || v.src || (v.querySelector('source') && v.querySelector('source').src) || '';
                                  if (s && s.indexOf('http') === 0) return s;
                                  v.muted = true;
                                  if (v.play) v.play().catch(function(){});
                                }
                              } catch(_) {}
                              return '';
                            })();
                        """.trimIndent()
                        for (delayMs in longArrayOf(300L, 1200L, 2500L)) {
                            handler.postDelayed({
                                if (done.get() || view == null) return@postDelayed
                                view.evaluateJavascript(poll) { raw ->
                                    val clean = raw?.trim('"').orEmpty()
                                    if (isDirectVideoUrl(clean)) {
                                        completeWith(
                                            InstagramMp4Result(
                                                mp4Url = clean,
                                                title = titleLabel,
                                                thumbnailUrl = null,
                                                headers = mapOf("User-Agent" to MOBILE_UA, "Referer" to referer)
                                            )
                                        )
                                    }
                                }
                            }, delayMs)
                        }
                    }
                }

                webView.loadUrl(urlsToTry.first())
                if (urlsToTry.size > 1) {
                    handler.postDelayed({
                        if (!done.get()) webView.loadUrl(urlsToTry[1])
                    }, 5500L)
                }
            }.onFailure {
                completeWith(null)
            }
        }

        try {
            deferred.await()
        } finally {
            completeWith(null)
        }
    }

    private fun httpGet(url: String, headers: Map<String, String>): String? {
        return runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 12_000
                for ((k, v) in headers) setRequestProperty(k, v)
            }
            try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
