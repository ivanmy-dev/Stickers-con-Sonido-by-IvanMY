package com.consecity.stickerssonido.media

import android.content.Context
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class InstagramMp4Result(
    val mp4Url: String,
    val title: String,
    val thumbnailUrl: String?,
    val headers: Map<String, String>
)

/** Extractor directo sin login para reels o publicaciones públicas y descargas MP4. */
object InstagramExtractor {

    private val SHORTCODE_REGEX = Regex(
        """instagram\.com/(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)""",
        RegexOption.IGNORE_CASE
    )

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

    fun extractShortcode(url: String): String? {
        return SHORTCODE_REGEX.find(url)?.groupValues?.getOrNull(1)
    }

    suspend fun resolvePublicMp4(
        context: Context,
        url: String,
        snifferWebView: WebView? = null,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): InstagramMp4Result? {
        val shortcode = extractShortcode(url) ?: return null

        onProgress(20, "Consultando embed público de Instagram...")
        withContext(Dispatchers.IO) {
            fetchFromEmbedHtml(shortcode)
        }?.let { return it }

        onProgress(40, "Consultando GraphQL público de Instagram...")
        withContext(Dispatchers.IO) {
            fetchFromAnonymousGraphQl(shortcode)
        }?.let { return it }

        if (snifferWebView != null) {
            onProgress(60, "Extrayendo MP4 desde visor interno...")
            MediaSniffer.sniffWithAttachedWebView(
                webView = snifferWebView,
                urlsToTry = listOf(
                    "https://www.instagram.com/reel/$shortcode/embed/captioned/",
                    "https://www.instagram.com/reel/$shortcode/"
                ),
                titleLabel = "Reel de Instagram ($shortcode)",
                referer = "https://www.instagram.com/"
            )?.let { return it }
        }

        return null
    }

    fun downloadDirectMp4(
        mp4Url: String,
        headers: Map<String, String>,
        destFile: File,
        onProgress: (Float, String) -> Unit
    ) {
        var currentUrl = mp4Url
        var redirects = 0
        while (redirects < 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", headers["User-Agent"] ?: MOBILE_UA)
                if (redirects == 0) {
                    val ref = if (headers.containsKey("Referer")) headers["Referer"] else "https://www.instagram.com/"
                    if (!ref.isNullOrBlank()) setRequestProperty("Referer", ref)
                    headers["Origin"]?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Origin", it) }
                    headers["Cookie"]?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Cookie", it) }
                }
                setRequestProperty("Accept", "*/*")
                for ((k, v) in headers) {
                    if (k !in listOf("User-Agent", "Referer", "Origin", "Cookie", "Accept")) {
                        setRequestProperty(k, v)
                    }
                }
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    if (!loc.isNullOrBlank()) {
                        currentUrl = URL(URL(currentUrl), loc).toString()
                        redirects++
                        continue
                    }
                }
                if (code !in 200..299) {
                    throw IllegalStateException("El servidor devolvió HTTP $code al descargar el MP4")
                }

                val ct = conn.contentType?.lowercase(Locale.ROOT).orEmpty()
                if (ct.contains("application/json") || ct.contains("text/plain")) {
                    val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val nestedUrl = MediaSniffer.extractVideoUrl(text)
                    if (!nestedUrl.isNullOrBlank()) {
                        currentUrl = nestedUrl
                        redirects++
                        continue
                    }
                    throw IllegalStateException("El convertidor devolvió texto en lugar de video")
                }
                if (ct.contains("text/html")) {
                    throw IllegalStateException("El enlace devolvió una página web (el token pudo expirar)")
                }

                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    destFile.outputStream().use { output ->
                        val buf = ByteArray(32 * 1024)
                        var downloaded = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            if (total > 0L) {
                                val pct = ((downloaded * 100f) / total).coerceIn(0f, 100f)
                                onProgress(pct, "${downloaded / 1024} KB")
                            }
                        }
                    }
                }
                return
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("Demasiadas redirecciones al descargar MP4")
    }

    private fun fetchFromEmbedHtml(shortcode: String): InstagramMp4Result? {
        val urls = listOf(
            "https://www.instagram.com/reel/$shortcode/embed/captioned/",
            "https://www.instagram.com/p/$shortcode/embed/captioned/",
            "https://www.instagram.com/reel/$shortcode/embed/"
        )
        for (target in urls) {
            val html = httpGet(target, mapOf(
                "User-Agent" to DESKTOP_UA,
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8"
            )) ?: continue

            val mp4 = extractVideoUrlFromText(html) ?: continue
            val thumb = extractThumbFromText(html)
            return InstagramMp4Result(
                mp4Url = mp4,
                title = "Reel de Instagram ($shortcode)",
                thumbnailUrl = thumb,
                headers = mapOf("User-Agent" to DESKTOP_UA, "Referer" to "https://www.instagram.com/")
            )
        }
        return null
    }

    private fun fetchFromAnonymousGraphQl(shortcode: String): InstagramMp4Result? {
        val gqlUrl = "https://www.instagram.com/graphql/query/" +
            "?query_hash=b3055c01b4b222b1a47dcaa5c5e24918" +
            "&variables=%7B%22shortcode%22%3A%22$shortcode%22%7D"

        val body = httpGet(gqlUrl, mapOf(
            "User-Agent" to DESKTOP_UA,
            "X-IG-App-ID" to "936619743392459",
            "X-Requested-With" to "XMLHttpRequest",
            "Referer" to "https://www.instagram.com/reel/$shortcode/"
        )) ?: return null

        val mp4 = extractVideoUrlFromText(body) ?: return null
        val thumb = extractThumbFromText(body)
        return InstagramMp4Result(
            mp4Url = mp4,
            title = "Reel de Instagram ($shortcode)",
            thumbnailUrl = thumb,
            headers = mapOf("User-Agent" to DESKTOP_UA, "Referer" to "https://www.instagram.com/")
        )
    }

    internal fun extractVideoUrlFromText(raw: String): String? {
        val patterns = listOf(
            Regex(""""video_url"\s*:\s*"([^"]+)""""),
            Regex(""""contentUrl"\s*:\s*"([^"]+)""""),
            Regex("""property=["']og:video(?::secure_url)?["']\s+content=["']([^"']+)["']"""),
            Regex("""<video[^>]+src=["']([^"']+)["']"""),
            Regex("""https?:\\?/\\?/[^"'\s\\<>]+\.mp4[^"'\s\\<>]*""")
        )
        for (rx in patterns) {
            val match = rx.find(raw) ?: continue
            val candidate = unescapeUrl(match.groupValues.getOrElse(1) { match.value })
            if (isValidMp4Url(candidate)) return candidate
        }
        return null
    }

    private fun extractThumbFromText(raw: String): String? {
        val patterns = listOf(
            Regex(""""thumbnail_src"\s*:\s*"([^"]+)""""),
            Regex(""""display_url"\s*:\s*"([^"]+)""""),
            Regex("""property=["']og:image["']\s+content=["']([^"']+)["']""")
        )
        for (rx in patterns) {
            val match = rx.find(raw) ?: continue
            val candidate = unescapeUrl(match.groupValues[1])
            if (candidate.startsWith("http")) return candidate
        }
        return null
    }

    internal fun unescapeUrl(raw: String): String {
        return raw
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("\\u002F", "/")
            .replace("\\u003D", "=")
            .replace("&amp;", "&")
            .trim()
    }

    private fun isValidMp4Url(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return (lower.startsWith("https://") || lower.startsWith("http://")) &&
            !lower.startsWith("blob:") &&
            (lower.contains(".mp4") || lower.contains("cdninstagram") || lower.contains("fbcdn"))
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
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
