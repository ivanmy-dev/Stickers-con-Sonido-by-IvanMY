package com.consecity.stickerssonido.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.consecity.stickerssonido.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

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

/** Verifica nuevas versiones en GitHub Releases y abre la descarga oficial en el navegador. */
object AppUpdater {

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

    fun openReleaseDownload(context: Context, release: AppReleaseInfo) {
        val targetUrl = release.apkUrl.ifBlank { latestReleaseWebUrl() }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
