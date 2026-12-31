package com.consecity.stickerssonido.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.consecity.stickerssonido.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val apkUrl: String,
    val apkName: String,
    val notes: String
)

sealed class UpdateCheckResult {
    data class Available(val release: AppReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

/** Verifica, descarga e instala actualizaciones oficiales desde GitHub Releases. */
object AppUpdater {

    private const val UPDATES_DIR = "updates"

    fun latestReleaseApiUrl(): String =
        "https://api.github.com/repos/${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}/releases/latest"

    fun latestReleaseWebUrl(): String =
        "https://github.com/${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}/releases/latest"

    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore('+').substringBefore('-').trim()

    fun isNewerVersion(remoteRaw: String, currentRaw: String): Boolean {
        val remoteParts = normalizeVersion(remoteRaw).split('.').map { it.toIntOrNull() ?: 0 }
        val currentParts = normalizeVersion(currentRaw).split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    internal fun isAllowedDownloadUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host == "github.com" ||
            host.endsWith(".github.com") ||
            host == "githubusercontent.com" ||
            host.endsWith(".githubusercontent.com")
    }

    fun updatesDir(context: Context): File = File(context.cacheDir, UPDATES_DIR)

    fun purgeCachedUpdates(context: Context) {
        runCatching { updatesDir(context).deleteRecursively() }
    }

    suspend fun checkLatestRelease(
        currentVersionName: String = BuildConfig.VERSION_NAME
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(latestReleaseApiUrl()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 7000
                readTimeout = 10000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "StickersConSonido-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code == 404) {
                conn.disconnect()
                return@withContext UpdateCheckResult.UpToDate(currentVersionName)
            }
            if (code !in 200..299) {
                conn.disconnect()
                return@withContext UpdateCheckResult.Error("GitHub respondió HTTP $code")
            }

            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val json = JSONObject(body)
            if (json.optBoolean("draft", false)) {
                return@withContext UpdateCheckResult.UpToDate(currentVersionName)
            }

            val tagName = json.optString("tag_name", "").trim()
            val remoteVer = normalizeVersion(tagName)
            if (remoteVer.isBlank() || !isNewerVersion(remoteVer, currentVersionName)) {
                return@withContext UpdateCheckResult.UpToDate(currentVersionName)
            }

            val assets = json.optJSONArray("assets")
            var chosenUrl = ""
            var chosenName = "Stickers-con-Sonido-v$remoteVer.apk"

            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val item = assets.optJSONObject(i) ?: continue
                    val name = item.optString("name", "")
                    val dlUrl = item.optString("browser_download_url", "")
                    if (name.endsWith(".apk", ignoreCase = true) && dlUrl.isNotBlank()) {
                        chosenUrl = dlUrl
                        chosenName = name
                        break
                    }
                }
            }

            val fallbackUrl = json.optString("html_url", "").ifBlank { latestReleaseWebUrl() }
            UpdateCheckResult.Available(
                AppReleaseInfo(
                    tagName = tagName,
                    versionName = remoteVer,
                    apkUrl = chosenUrl.ifBlank { fallbackUrl },
                    apkName = chosenName,
                    notes = json.optString("body", "").trim()
                )
            )
        } catch (t: Throwable) {
            UpdateCheckResult.Error(t.message ?: "No se pudo consultar actualizaciones")
        }
    }

    suspend fun downloadReleaseApk(
        context: Context,
        release: AppReleaseInfo,
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        require(isAllowedDownloadUrl(release.apkUrl)) {
            "Origen de descarga no permitido"
        }

        purgeCachedUpdates(context)
        val dir = updatesDir(context).apply { mkdirs() }
        val safeName = release.apkName
            .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            .ifBlank { "Stickers-con-Sonido-update.apk" }
        val outFile = File(dir, safeName)

        var currentUrl = release.apkUrl
        var redirects = 0
        var downloaded = false

        while (redirects < 6 && !downloaded) {
            require(isAllowedDownloadUrl(currentUrl)) {
                "Redirección fuera de GitHub no permitida"
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "StickersConSonido-Android/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", "application/vnd.android.package-archive,application/octet-stream,*/*")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("Redirección sin destino")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code al descargar APK")
                }

                val totalBytes = conn.contentLengthLong
                var readBytes = 0L
                var lastPct = -1
                conn.inputStream.use { input ->
                    outFile.outputStream().use { output ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n == -1) break
                            output.write(buf, 0, n)
                            readBytes += n
                            if (totalBytes > 0L) {
                                val pct = ((readBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }
                downloaded = true
            } finally {
                conn.disconnect()
            }
        }

        if (!downloaded || !outFile.exists() || outFile.length() < 1_000_000L) {
            outFile.delete()
            throw IllegalStateException("El archivo descargado no es un APK válido")
        }

        val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageArchiveInfo(
                outFile.absolutePath,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(outFile.absolutePath, 0)
        }

        if (archiveInfo == null || archiveInfo.packageName != BuildConfig.APPLICATION_ID) {
            outFile.delete()
            throw IllegalStateException("El paquete descargado no corresponde a esta aplicación")
        }

        onProgress(100)
        outFile
    }

    fun launchApkInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun openReleaseDownload(context: Context, release: AppReleaseInfo) {
        val targetUrl = release.apkUrl.ifBlank { latestReleaseWebUrl() }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
