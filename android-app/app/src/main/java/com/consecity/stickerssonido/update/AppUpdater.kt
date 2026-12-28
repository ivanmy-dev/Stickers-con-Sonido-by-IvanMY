package com.consecity.stickerssonido.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.consecity.stickerssonido.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val apkUrl: String,
    val apkName: String,
    val apkSizeBytes: Long,
    val notes: String
)

sealed class UpdateCheckResult {
    data class Available(val release: AppReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

/** Verifica, descarga e instala actualizaciones publicadas en GitHub Releases. */
object AppUpdater {

    private const val UPDATES_DIR = "updates"

    fun latestReleaseApiUrl(): String =
        "https://api.github.com/repos/${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}/releases/latest"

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
            var chosenSize = 0L

            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val item = assets.optJSONObject(i) ?: continue
                    val name = item.optString("name", "")
                    val dlUrl = item.optString("browser_download_url", "")
                    if (name.endsWith(".apk", ignoreCase = true) && dlUrl.isNotBlank()) {
                        chosenUrl = dlUrl
                        chosenName = name
                        chosenSize = item.optLong("size", 0L)
                        break
                    }
                }
            }

            if (chosenUrl.isBlank()) {
                return@withContext UpdateCheckResult.Error("La nueva versión ($tagName) aún no tiene archivo APK adjunto")
            }

            UpdateCheckResult.Available(
                AppReleaseInfo(
                    tagName = tagName,
                    versionName = remoteVer,
                    apkUrl = chosenUrl,
                    apkName = chosenName,
                    apkSizeBytes = chosenSize,
                    notes = json.optString("body", "").trim()
                )
            )
        } catch (t: Throwable) {
            UpdateCheckResult.Error(t.message ?: "No se pudo consultar actualizaciones")
        }
    }

    suspend fun downloadApk(
        context: Context,
        release: AppReleaseInfo,
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, UPDATES_DIR).apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        val safeName = release.apkName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "Stickers-con-Sonido-v${release.versionName}.apk" }
        val outFile = File(dir, safeName)

        val conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 10000
            readTimeout = 30000
            setRequestProperty("User-Agent", "StickersConSonido-Android/${BuildConfig.VERSION_NAME}")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw IllegalStateException("Error descargando APK (HTTP $code)")
        }

        val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
        conn.inputStream.use { input ->
            FileOutputStream(outFile).use { output ->
                val buf = ByteArray(16 * 1024)
                var downloaded = 0L
                var lastPct = -1
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    downloaded += n
                    if (totalBytes > 0L) {
                        val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                }
            }
        }
        conn.disconnect()
        if (!outFile.exists() || outFile.length() < 100_000L) {
            outFile.delete()
            throw IllegalStateException("El APK descargado quedó incompleto")
        }
        onProgress(100)
        outFile
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
    }

    fun openInstallPermissionSettings(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(intent)
        }
    }

    fun launchApkInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    fun cleanupOldUpdates(context: Context) {
        runCatching {
            File(context.cacheDir, UPDATES_DIR).deleteRecursively()
        }
    }
}
