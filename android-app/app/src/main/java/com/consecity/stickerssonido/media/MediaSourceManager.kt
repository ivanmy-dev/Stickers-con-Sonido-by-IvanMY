package com.consecity.stickerssonido.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.WebView
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

data class RemoteMediaInfo(
    val url: String,
    val title: String,
    val durationSec: Double,
    val extractor: String,
    val thumbnailUrl: String?,
    val previewStreamUrl: String?,
    val previewHeaders: Map<String, String>,
    val localPreviewFile: File? = null,
    val isStillImage: Boolean = false
)

enum class LocalKind { VIDEO, IMAGE, AUDIO }

data class LocalMediaInfo(
    val file: File,
    val displayName: String,
    val kind: LocalKind,
    val durationSec: Double,
    val width: Int,
    val height: Int
)

object MediaSourceManager {

    private const val MAX_REMOTE_IMAGE_BYTES = 25 * 1024 * 1024
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    private val URL_REGEX = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isBlank()) continue
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            val value = if (idx >= 0) pair.substring(idx + 1) else ""
            val decKey = runCatching { URLDecoder.decode(key, "UTF-8") }.getOrDefault(key)
            val decVal = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            if (decKey.isNotBlank() && !out.containsKey(decKey)) {
                out[decKey] = decVal
            }
        }
        return out
    }

    private fun parseUriParts(rawUrl: String): Triple<String, String, Map<String, String>> {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull()
        if (uri != null && !uri.host.isNullOrBlank()) {
            return Triple(
                uri.host.lowercase(Locale.ROOT),
                uri.path?.lowercase(Locale.ROOT).orEmpty(),
                parseQueryParams(uri.rawQuery)
            )
        }
        val androidUri = runCatching { Uri.parse(rawUrl.trim()) }.getOrNull()
        val host = runCatching { androidUri?.host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        val path = runCatching { androidUri?.path?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        val rawQ = runCatching { androidUri?.encodedQuery }.getOrNull()
        return Triple(host, path, parseQueryParams(rawQ))
    }

    fun extractUrl(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null
        return URL_REGEX.find(rawText.trim())?.value
    }

    fun normalizeUrl(rawUrl: String): String {
        val parsed = runCatching { Uri.parse(rawUrl.trim()) }.getOrNull() ?: return rawUrl.trim()
        val host = parsed.host?.lowercase(Locale.ROOT).orEmpty()
        if (host.contains("instagram.com")) {
            val cleanPath = (parsed.path ?: "").replace("/reels/", "/reel/")
            return "https://www.instagram.com$cleanPath"
        }
        return rawUrl.trim()
    }

    fun isInstagramUrl(url: String): Boolean = url.lowercase(Locale.ROOT).contains("instagram.com")

    fun isFacebookUrl(url: String): Boolean {
        val l = url.lowercase(Locale.ROOT)
        return l.contains("facebook.com") || l.contains("fb.watch")
    }

    fun isTikTokUrl(url: String): Boolean = url.lowercase(Locale.ROOT).contains("tiktok.com")

    fun isSocialVideoPlatform(url: String): Boolean {
        val l = url.lowercase(Locale.ROOT)
        return l.contains("youtube.com") || l.contains("youtu.be") ||
            l.contains("instagram.com") || l.contains("facebook.com") ||
            l.contains("fb.watch") || l.contains("tiktok.com") ||
            l.contains("twitter.com") || l.contains("x.com")
    }

    private fun isGoogleDomain(host: String): Boolean {
        return host == "google.com" || host.endsWith(".google.com") ||
            Regex("""(^|\.)google\.[a-z]{2,3}(\.[a-z]{2})?$""").matches(host)
    }

    private fun isGoogleShortLink(host: String): Boolean {
        return host == "images.app.goo.gl" || host == "goo.gl" || host == "share.google" || host == "g.co"
    }

    private fun isGoogleImageCdn(host: String): Boolean {
        return (host.startsWith("encrypted-tbn") && host.endsWith(".gstatic.com")) ||
            host.endsWith(".googleusercontent.com")
    }

    private fun hasDirectImageExtension(url: String): Boolean {
        val (_, path, _) = parseUriParts(url)
        val cleanPath = path.ifBlank { url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT) }
        return cleanPath.endsWith(".jpg") || cleanPath.endsWith(".jpeg") || cleanPath.endsWith(".png") ||
            cleanPath.endsWith(".webp") || cleanPath.endsWith(".gif") || cleanPath.endsWith(".bmp") ||
            cleanPath.endsWith(".avif")
    }

    fun isLikelyImageLink(url: String): Boolean {
        val (host, path, _) = parseUriParts(url)
        if (isGoogleImageCdn(host) || isGoogleShortLink(host)) return true
        if (isGoogleDomain(host) && (path.startsWith("/imgres") || path.startsWith("/url"))) return true
        return hasDirectImageExtension(url)
    }

    /** Extrae la URL directa de imagen desde enlaces de Google Images (imgres, url o CDN). */
    fun extractGoogleImageCandidate(rawUrl: String): String? {
        val (host, path, query) = parseUriParts(rawUrl)
        if (isGoogleDomain(host)) {
            if (path.startsWith("/imgres")) {
                return query["imgurl"]?.takeIf { it.startsWith("http", ignoreCase = true) }
            }
            if (path.startsWith("/url")) {
                val target = query["url"] ?: query["q"]
                if (!target.isNullOrBlank() && target.startsWith("http", ignoreCase = true)) {
                    return extractGoogleImageCandidate(target) ?: target
                }
            }
        }
        return null
    }

    private data class ImageDownloadSpec(
        val primaryUrl: String,
        val referer: String? = null,
        val fallbackUrl: String? = null
    )

    private fun resolveImageCandidates(rawUrl: String): ImageDownloadSpec {
        var current = rawUrl.trim()
        val (initialHost, _, _) = parseUriParts(current)

        if (isGoogleShortLink(initialHost)) {
            current = MediaSniffer.resolveRedirects(current)
            val (afterHost, _, _) = parseUriParts(current)
            if (isGoogleShortLink(afterHost)) {
                fetchGoogleShortLinkTarget(current)?.let { current = it }
            }
        }

        val (host, path, query) = parseUriParts(current)
        if (isGoogleDomain(host) && path.startsWith("/imgres")) {
            val imgUrl = query["imgurl"]?.takeIf { it.startsWith("http", ignoreCase = true) }
            val refUrl = query["imgrefurl"]?.takeIf { it.startsWith("http", ignoreCase = true) }
            val tbnId = query["tbnid"]?.takeIf { it.isNotBlank() }
            val tbnFallback = tbnId?.let { "https://encrypted-tbn0.gstatic.com/images?q=tbn:$it" }
            if (imgUrl != null) {
                return ImageDownloadSpec(primaryUrl = imgUrl, referer = refUrl, fallbackUrl = tbnFallback)
            }
            if (tbnFallback != null) {
                return ImageDownloadSpec(primaryUrl = tbnFallback)
            }
        }

        val unwrapped = extractGoogleImageCandidate(current)
        if (unwrapped != null) {
            return ImageDownloadSpec(primaryUrl = unwrapped)
        }
        return ImageDownloadSpec(primaryUrl = current)
    }

    private fun fetchGoogleShortLinkTarget(shortUrl: String): String? {
        val html = httpGetText(shortUrl) ?: return null
        val imgresMatch = Regex("""https?://(?:www\.)?google\.[^"'\s<>]+/imgres\?[^"'\s<>]+""").find(html)
        if (imgresMatch != null) return imgresMatch.value.replace("&amp;", "&")
        val ogImage = Regex("""property=["']og:image["']\s+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(html)
            ?: Regex("""content=["']([^"']+)["']\s+property=["']og:image["']""", RegexOption.IGNORE_CASE).find(html)
        return ogImage?.groupValues?.getOrNull(1)?.replace("&amp;", "&")
    }

    private fun httpGetText(url: String): String? {
        return runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", DESKTOP_UA)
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

    private suspend fun tryProbeAndDownloadRemoteImage(
        context: Context,
        cleanUrl: String,
        onProgress: (Int, String) -> Unit
    ): RemoteMediaInfo? {
        onProgress(20, "Descargando imagen del link...")
        val downloaded = withContext(Dispatchers.IO) {
            val spec = resolveImageCandidates(cleanUrl)
            val attempts = buildList {
                add(spec.primaryUrl to spec.referer)
                if (!spec.referer.isNullOrBlank()) {
                    add(spec.primaryUrl to null)
                }
                if (!spec.fallbackUrl.isNullOrBlank()) {
                    add(spec.fallbackUrl to "https://www.google.com/")
                }
            }.distinct()

            var savedFile: File? = null
            for ((candUrl, ref) in attempts) {
                savedFile = downloadImageToCache(context, candUrl, ref)
                if (savedFile != null) break
            }
            savedFile
        } ?: return null

        val localMeta = inspectLocalFile(downloaded, "Imagen web", "")
        onProgress(100, "Imagen lista")
        return RemoteMediaInfo(
            url = cleanUrl,
            title = "Imagen web",
            durationSec = localMeta.durationSec,
            extractor = "Imagen web",
            thumbnailUrl = null,
            previewStreamUrl = null,
            previewHeaders = emptyMap(),
            localPreviewFile = downloaded,
            isStillImage = (localMeta.kind == LocalKind.IMAGE)
        )
    }

    private fun downloadImageToCache(context: Context, url: String, referer: String?): File? {
        var current = url
        var redirects = 0
        while (redirects < 5) {
            val conn = runCatching {
                (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    setRequestProperty("User-Agent", DESKTOP_UA)
                    setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                    if (!referer.isNullOrBlank()) {
                        setRequestProperty("Referer", referer)
                    }
                }
            }.getOrNull() ?: return null

            var nextUrl: String? = null
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    if (!loc.isNullOrBlank()) {
                        nextUrl = URL(URL(current), loc).toString()
                    }
                }
                if (nextUrl != null) {
                    current = nextUrl
                    redirects++
                    continue
                }
                if (code !in 200..299) return null

                val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val isImageMime = contentType.startsWith("image/")
                val isBinaryFallback = (contentType.isBlank() || contentType == "application/octet-stream") &&
                    hasDirectImageExtension(current)
                if (!isImageMime && !isBinaryFallback) return null

                val rawBytes = conn.inputStream.use { input ->
                    val baos = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        total += read
                        if (total > MAX_REMOTE_IMAGE_BYTES) return null
                        baos.write(buf, 0, read)
                    }
                    baos.toByteArray()
                }
                if (rawBytes.size < 64) return null

                val ext = mimeToExt(contentType).takeIf { it != "bin" }
                    ?: current.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.ROOT)
                        .takeIf { it in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif") }
                    ?: "jpg"

                if (ext == "gif") {
                    val outGif = TempWorkDir.imagePreviewFile(context, "gif")
                    outGif.writeBytes(rawBytes)
                    return outGif
                }

                // Decodificar imagen para validar y normalizar formatos WebP/AVIF/BMP a PNG compatible con FFmpeg
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

                return if (ext == "jpg" || ext == "jpeg" || ext == "png") {
                    val outFile = TempWorkDir.imagePreviewFile(context, if (ext == "jpeg") "jpg" else ext)
                    outFile.writeBytes(rawBytes)
                    outFile
                } else {
                    val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
                    try {
                        val outPng = TempWorkDir.imagePreviewFile(context, "png")
                        outPng.outputStream().use { os ->
                            bmp.compress(Bitmap.CompressFormat.PNG, 100, os)
                        }
                        outPng
                    } finally {
                        bmp.recycle()
                    }
                }
            } catch (_: Throwable) {
                return null
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    suspend fun probeRemoteUrl(
        context: Context,
        rawUrl: String,
        snifferWebView: WebView? = null,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): RemoteMediaInfo {
        TempWorkDir.purgePreview(context)
        val cleanUrl = normalizeUrl(rawUrl)

        // 0) Enlaces de imágenes de Google o URLs directas de imagen
        if (!isSocialVideoPlatform(cleanUrl) && isLikelyImageLink(cleanUrl)) {
            val imageResult = tryProbeAndDownloadRemoteImage(context, cleanUrl, onProgress)
            if (imageResult != null) return imageResult
            val (host, _, _) = parseUriParts(cleanUrl)
            if (isGoogleDomain(host) || isGoogleShortLink(host) || isGoogleImageCdn(host)) {
                throw IllegalStateException("No se pudo descargar la imagen de ese link de Google. Prueba copiando la imagen directamente o usando 'Examinar'.")
            }
        }

        // 1) Instagram o Facebook: intentar extracción directa MP4 sin login primero
        if (isInstagramUrl(cleanUrl) || isFacebookUrl(cleanUrl)) {
            val resolvedDirect = if (isInstagramUrl(cleanUrl)) {
                onProgress(12, "Iniciando convertidor interno de Instagram...")
                InstagramExtractor.resolvePublicMp4(context, cleanUrl, snifferWebView, onProgress)
            } else {
                onProgress(15, "Resolviendo link de Facebook...")
                val finalFbUrl = withContext(Dispatchers.IO) { MediaSniffer.resolveRedirects(cleanUrl) }
                withContext(Dispatchers.IO) { MediaSniffer.tryDirectFacebookFetch(finalFbUrl) }
                    ?: snifferWebView?.let { wv ->
                        onProgress(45, "Extrayendo MP4 desde visor de Facebook...")
                        MediaSniffer.sniffWithAttachedWebView(
                            webView = wv,
                            urlsToTry = listOf(finalFbUrl, finalFbUrl.replace("www.facebook.com", "m.facebook.com")),
                            titleLabel = "Video de Facebook",
                            referer = "https://www.facebook.com/"
                        )
                    }
            }

            if (resolvedDirect != null) {
                onProgress(70, "Descargando vista previa temporal...")
                val previewFile = TempWorkDir.previewFile(context)
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        InstagramExtractor.downloadDirectMp4(
                            resolvedDirect.mp4Url,
                            resolvedDirect.headers,
                            previewFile
                        ) { pct, _ ->
                            onProgress((70 + pct * 0.25f).toInt().coerceIn(70, 95), "Descargando vista previa...")
                        }
                        previewFile.exists() && previewFile.length() > 1024L
                    }.getOrDefault(false)
                }
                if (ok) {
                    val localMeta = inspectLocalFile(previewFile, resolvedDirect.title, "video/mp4")
                    onProgress(100, "Vista previa lista")
                    return RemoteMediaInfo(
                        url = cleanUrl,
                        title = resolvedDirect.title,
                        durationSec = localMeta.durationSec,
                        extractor = if (isInstagramUrl(cleanUrl)) "Instagram MP4" else "Facebook MP4",
                        thumbnailUrl = resolvedDirect.thumbnailUrl,
                        previewStreamUrl = null,
                        previewHeaders = emptyMap(),
                        localPreviewFile = previewFile
                    )
                }
                previewFile.delete()
            }
        }

        // 2) Extractor yt-dlp (YouTube, TikTok, X, y respaldo de IG/FB)
        onProgress(25, "Consultando metadatos del link...")
        val effectiveUrl = if (isFacebookUrl(cleanUrl)) {
            withContext(Dispatchers.IO) { MediaSniffer.resolveRedirects(cleanUrl) }
        } else {
            cleanUrl
        }

        val info: VideoInfo = try {
            withContext(Dispatchers.IO) {
                try {
                    YoutubeDL.getInstance().getInfo(buildProbeRequest(effectiveUrl))
                } catch (firstErr: Throwable) {
                    onProgress(45, "Actualizando motor de links y reintentando...")
                    runCatching { YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE) }
                    try {
                        YoutubeDL.getInstance().getInfo(buildProbeRequest(effectiveUrl))
                    } catch (secondErr: Throwable) {
                        throw friendlyRemoteError(cleanUrl, secondErr)
                    }
                }
            }
        } catch (ytErr: Throwable) {
            if (!isSocialVideoPlatform(cleanUrl)) {
                tryProbeAndDownloadRemoteImage(context, cleanUrl, onProgress)?.let { return it }
            }
            throw ytErr
        }

        val duration = max(0.0, info.duration.toDouble())
        val title = info.title?.takeIf { it.isNotBlank() } ?: "Video web"
        val extractor = info.extractor ?: "web"

        // Para TikTok y clips cortos (<= 90s), descargamos la vista previa local en caché para evitar
        // pantallas negras en VideoView por cookies/redirecciones del CDN; se reutiliza al crear el sticker.
        val shouldCachePreviewLocally = isTikTokUrl(cleanUrl) ||
            isInstagramUrl(cleanUrl) ||
            isFacebookUrl(cleanUrl) ||
            (duration in 0.5..90.0)

        if (shouldCachePreviewLocally) {
            val previewFile = TempWorkDir.previewFile(context)
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val req = YoutubeDLRequest(effectiveUrl).apply {
                        addOption("--no-playlist")
                        addOption("--no-mtime")
                        addOption("--extractor-retries", "2")
                        addOption("-f", "bv*[height<=720][ext=mp4]+ba[ext=m4a]/b[height<=720][ext=mp4]/b")
                        addOption("--merge-output-format", "mp4")
                        addOption("-o", previewFile.absolutePath)
                    }
                    YoutubeDL.getInstance().execute(req, "prev_${System.currentTimeMillis()}") { pct, _, _ ->
                        val scaled = (55 + pct.coerceIn(0f, 100f) * 0.40f).toInt().coerceIn(55, 95)
                        onProgress(scaled, "Cargando vista previa...")
                    }
                    previewFile.exists() && previewFile.length() > 1024L
                }.getOrDefault(false)
            }
            if (ok) {
                val localMeta = inspectLocalFile(previewFile, title, "video/mp4")
                onProgress(100, "Vista previa lista")
                return RemoteMediaInfo(
                    url = cleanUrl,
                    title = title,
                    durationSec = if (localMeta.durationSec > 0) localMeta.durationSec else duration,
                    extractor = extractor,
                    thumbnailUrl = info.thumbnail,
                    previewStreamUrl = null,
                    previewHeaders = emptyMap(),
                    localPreviewFile = previewFile
                )
            }
            previewFile.delete()
        }

        onProgress(90, "Preparando stream de vista previa...")
        val (streamUrl, streamHeaders) = pickPreviewStream(info)
        onProgress(100, "Link analizado")
        return RemoteMediaInfo(
            url = cleanUrl,
            title = title,
            durationSec = duration,
            extractor = extractor,
            thumbnailUrl = info.thumbnail,
            previewStreamUrl = streamUrl,
            previewHeaders = streamHeaders,
            localPreviewFile = null
        )
    }

    private fun friendlyRemoteError(url: String, err: Throwable): Throwable {
        val raw = err.message.orEmpty()
        return if (isInstagramUrl(url) || isFacebookUrl(url)) {
            val detail = when {
                raw.contains("login", ignoreCase = true) || raw.contains("rate-limit", ignoreCase = true) ||
                    raw.contains("not available", ignoreCase = true) ->
                    "Meta bloqueó este video sin sesión o es privado."
                raw.contains("broken", ignoreCase = true) ->
                    "Facebook/Instagram cambió su formato para este tipo de link."
                else -> "No se pudo extraer el video de este link."
            }
            IllegalStateException("$detail Puedes descargarlo por fuera y cargarlo con 'Examinar'.")
        } else {
            err
        }
    }

    private fun buildProbeRequest(cleanUrl: String): YoutubeDLRequest {
        return YoutubeDLRequest(cleanUrl).apply {
            addOption("--no-playlist")
            addOption("--extractor-retries", "2")
            if (isInstagramUrl(cleanUrl)) {
                addOption("--add-header", "Referer:https://www.instagram.com/")
            }
        }
    }

    private fun pickPreviewStream(info: VideoInfo): Pair<String?, Map<String, String>> {
        val formats = info.formats.orEmpty()
        val progressiveMp4 = formats
            .filter {
                !it.url.isNullOrBlank() &&
                    it.ext.equals("mp4", ignoreCase = true) &&
                    !it.vcodec.isNullOrBlank() && it.vcodec != "none" &&
                    !it.acodec.isNullOrBlank() && it.acodec != "none"
            }
            .sortedWith(compareBy<com.yausername.youtubedl_android.mapper.VideoFormat> { it.height > 720 }
                .thenByDescending { it.height })
            .firstOrNull()

        if (progressiveMp4 != null) {
            return progressiveMp4.url to (progressiveMp4.httpHeaders ?: info.httpHeaders ?: emptyMap())
        }

        val anyPlayable = formats.firstOrNull {
            !it.url.isNullOrBlank() && !it.vcodec.isNullOrBlank() && it.vcodec != "none"
        }
        if (anyPlayable != null) {
            return anyPlayable.url to (anyPlayable.httpHeaders ?: info.httpHeaders ?: emptyMap())
        }

        val direct = info.url?.takeIf { it.isNotBlank() } ?: info.manifestUrl?.takeIf { it.isNotBlank() }
        return direct to (info.httpHeaders ?: emptyMap())
    }

    /** Descarga el tramo [startSec, endSec] o reutiliza la vista previa ya guardada en [workDir]. */
    suspend fun downloadForSticker(
        context: Context,
        rawUrl: String,
        startSec: Double,
        endSec: Double,
        workDir: File,
        processId: String,
        existingPreviewFile: File? = null,
        onProgress: (Float, String) -> Unit
    ): Pair<File, Boolean> {
        if (existingPreviewFile != null && existingPreviewFile.exists() && existingPreviewFile.length() > 64L) {
            val ext = existingPreviewFile.extension.ifBlank { "mp4" }
            val dest = File(workDir, "reused_preview.$ext")
            withContext(Dispatchers.IO) {
                existingPreviewFile.copyTo(dest, overwrite = true)
            }
            onProgress(100f, "Clip listo")
            return dest to false
        }

        val cleanUrl = normalizeUrl(rawUrl)
        val cleanStart = max(0.0, startSec)
        val cleanEnd = max(cleanStart + 0.5, endSec)

        val effectiveUrl = if (isFacebookUrl(cleanUrl)) {
            withContext(Dispatchers.IO) { MediaSniffer.resolveRedirects(cleanUrl) }
        } else {
            cleanUrl
        }

        return withContext(Dispatchers.IO) {
            if (!isInstagramUrl(cleanUrl) && !isFacebookUrl(cleanUrl)) {
                val partialDir = File(workDir, "partial").apply { mkdirs() }
                try {
                    val req = buildDownloadRequest(effectiveUrl, partialDir).apply {
                        addOption("--download-sections", "*${formatTime(cleanStart)}-${formatTime(cleanEnd)}")
                        addOption("--force-keyframes-at-cuts")
                    }
                    YoutubeDL.getInstance().execute(req, "${processId}_partial") { progress, _, line ->
                        onProgress(progress.coerceIn(0f, 100f), line)
                    }
                    findDownloadedFile(partialDir)?.let { return@withContext it to true }
                } catch (_: Throwable) {
                    partialDir.deleteRecursively()
                }
            }

            val fullDir = File(workDir, "full").apply { mkdirs() }
            val req = buildDownloadRequest(effectiveUrl, fullDir)
            YoutubeDL.getInstance().execute(req, "${processId}_full") { progress, _, line ->
                onProgress(progress.coerceIn(0f, 100f), line)
            }
            val downloaded = findDownloadedFile(fullDir)
                ?: throw IllegalStateException("No se encontró el archivo descargado para procesar")
            downloaded to false
        }
    }

    private fun buildDownloadRequest(cleanUrl: String, outDir: File): YoutubeDLRequest {
        return YoutubeDLRequest(cleanUrl).apply {
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("--extractor-retries", "2")
            addOption("-f", "bv*[height<=720][ext=mp4]+ba[ext=m4a]/b[height<=720][ext=mp4]/bv*[height<=720]+ba/b")
            addOption("--merge-output-format", "mp4")
            if (isInstagramUrl(cleanUrl)) {
                addOption("--add-header", "Referer:https://www.instagram.com/")
            }
            addOption("-o", "${outDir.absolutePath}/clip.%(ext)s")
        }
    }

    private fun findDownloadedFile(dir: File): File? {
        return dir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.length() }
    }

    fun copyUriToWorkDir(context: Context, uri: Uri, workDir: File, prefix: String = "local"): LocalMediaInfo {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: ""
        val displayName = queryDisplayName(context, uri) ?: "${prefix}_media"
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            .ifBlank { mimeToExt(mime) }
        val outFile = File(workDir, "${prefix}_${System.currentTimeMillis()}.$ext")
        resolver.openInputStream(uri)?.use { input ->
            outFile.outputStream().use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        } ?: throw IllegalStateException("No se pudo abrir el archivo seleccionado")

        return inspectLocalFile(outFile, displayName, mime)
    }

    fun inspectLocalFile(file: File, displayName: String = file.name, mimeHint: String = ""): LocalMediaInfo {
        val lower = file.name.lowercase(Locale.ROOT)
        val kind = when {
            mimeHint.startsWith("audio/") || lower.endsWith(".mp3") || lower.endsWith(".ogg") ||
                lower.endsWith(".wav") || lower.endsWith(".m4a") || lower.endsWith(".aac") ||
                lower.endsWith(".opus") -> LocalKind.AUDIO
            mimeHint.startsWith("image/") && !mimeHint.contains("gif") && !lower.endsWith(".gif") -> LocalKind.IMAGE
            else -> LocalKind.VIDEO
        }

        if (kind == LocalKind.IMAGE) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            return LocalMediaInfo(file, displayName, LocalKind.IMAGE, 0.0, opts.outWidth, opts.outHeight)
        }

        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDoubleOrNull() ?: 0.0
            val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            LocalMediaInfo(file, displayName, kind, durMs / 1000.0, w, h)
        } catch (_: Throwable) {
            LocalMediaInfo(file, displayName, kind, 0.0, 0, 0)
        } finally {
            runCatching { mmr.release() }
        }
    }

    fun updateYtDlp(context: Context): YoutubeDL.UpdateStatus? {
        return YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun mimeToExt(mime: String): String = when {
        mime.contains("mp4") -> "mp4"
        mime.contains("webm") -> "webm"
        mime.contains("gif") -> "gif"
        mime.contains("png") -> "png"
        mime.contains("webp") -> "webp"
        mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
        mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
        mime.contains("ogg") -> "ogg"
        mime.contains("wav") -> "wav"
        else -> "bin"
    }

    private fun formatTime(seconds: Double): String {
        val total = max(0, (seconds * 1000.0).roundToInt())
        val h = total / 3_600_000
        val m = (total % 3_600_000) / 60_000
        val s = (total % 60_000) / 1000.0
        return String.format(Locale.US, "%02d:%02d:%05.2f", h, m, s)
    }
}
