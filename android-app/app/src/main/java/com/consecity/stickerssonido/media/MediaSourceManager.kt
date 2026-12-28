package com.consecity.stickerssonido.media

import android.content.Context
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
import java.io.File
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
    val localPreviewFile: File? = null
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

    private val URL_REGEX = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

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

    suspend fun probeRemoteUrl(
        context: Context,
        rawUrl: String,
        snifferWebView: WebView? = null,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): RemoteMediaInfo {
        TempWorkDir.purgePreview(context)
        val cleanUrl = normalizeUrl(rawUrl)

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

        val info = withContext(Dispatchers.IO) {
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
        if (existingPreviewFile != null && existingPreviewFile.exists() && existingPreviewFile.length() > 1024L) {
            val dest = File(workDir, "reused_preview.mp4")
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
