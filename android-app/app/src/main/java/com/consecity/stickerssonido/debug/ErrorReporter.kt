package com.consecity.stickerssonido.debug

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import com.consecity.stickerssonido.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.PrintWriter
import java.io.StringWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Envía reportes de error sanitizados al Worker de Cloudflare (hacia Discord) en segundo plano. */
object ErrorReporter {

    private const val TAG = "ErrorReporter"
    private const val PREFS_NAME = "error_reporter_prefs"
    private const val KEY_PENDING_CRASH = "pending_crash_log"
    private const val DEBOUNCE_MS = 2_500L
    private const val COOLDOWN_MS = 5 * 60_000L
    private const val MAX_LOG_CHARS = 42_000

    private val initialized = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContext: Context? = null
    private var pendingJob: Job? = null
    private var lastSentAtMs: Long = 0L
    private var lastSentHash: String? = null

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (!initialized.compareAndSet(false, true)) return

        installCrashHandler(ctx)

        scope.launch {
            flushPendingCrash(ctx)
        }

        scope.launch {
            AppErrorLog.errorCount.collect { count ->
                if (count <= 0) return@collect
                pendingJob?.cancel()
                pendingJob = scope.launch {
                    delay(DEBOUNCE_MS)
                    trySendCurrentLog(ctx)
                }
            }
        }
    }

    private fun installCrashHandler(ctx: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val existing = AppErrorLog.logText.value
                val crashText = buildString {
                    append("[FATAL/Crash] Thread=").append(thread.name).append('\n')
                    append(sw.toString().take(12_000))
                    if (existing.isNotBlank()) {
                        append("\n\n--- Log previo ---\n").append(existing)
                    }
                }
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_PENDING_CRASH, sanitizeLog(crashText).take(MAX_LOG_CHARS))
                    .commit()
            }
            prev?.uncaughtException(thread, throwable)
        }
    }

    private fun flushPendingCrash(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val pending = prefs.getString(KEY_PENDING_CRASH, null)?.takeIf { it.isNotBlank() } ?: return
        if (!isOnline(ctx)) return
        val ok = postReport(
            endpointUrl = BuildConfig.ERROR_REPORT_URL,
            version = BuildConfig.VERSION_NAME,
            device = deviceSummary(),
            sanitizedLog = pending
        )
        if (ok) {
            prefs.edit().remove(KEY_PENDING_CRASH).apply()
            lastSentAtMs = System.currentTimeMillis()
        }
    }

    private fun trySendCurrentLog(ctx: Context) {
        val endpoint = BuildConfig.ERROR_REPORT_URL
        if (endpoint.isBlank() || !isOnline(ctx)) return

        val raw = AppErrorLog.logText.value
        if (!shouldAutoReport(raw)) return

        val now = System.currentTimeMillis()
        if (lastSentAtMs > 0L && now - lastSentAtMs < COOLDOWN_MS) return

        val sanitized = sanitizeLog(raw).takeLast(MAX_LOG_CHARS)
        val hash = sha256Hex(sanitized)
        if (hash == lastSentHash) return

        if (postReport(endpoint, BuildConfig.VERSION_NAME, deviceSummary(), sanitized)) {
            lastSentAtMs = System.currentTimeMillis()
            lastSentHash = hash
        }
    }

    suspend fun sendReportNow(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        val ctx = context.applicationContext
        val endpoint = BuildConfig.ERROR_REPORT_URL
        if (endpoint.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Endpoint de reportes no configurado"))
        }
        if (!isOnline(ctx)) {
            return@withContext Result.failure(IllegalStateException("Sin conexión a internet"))
        }
        val raw = AppErrorLog.logText.value
        if (raw.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No hay eventos registrados todavía"))
        }
        val sanitized = sanitizeLog(raw).takeLast(MAX_LOG_CHARS)
        val payloadLog = "[MANUAL_REPORT]\n$sanitized"
        val ok = postReport(endpoint, BuildConfig.VERSION_NAME, deviceSummary(), payloadLog)
        if (ok) {
            lastSentAtMs = System.currentTimeMillis()
            lastSentHash = sha256Hex(sanitized)
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException("El servidor de reportes no respondió"))
        }
    }

    internal fun shouldAutoReport(rawLog: String): Boolean {
        if (rawLog.isBlank()) return false
        val entries = rawLog.split("\n\n")
        val errorEntries = entries.filter { it.contains("[ERROR/") || it.contains("[FATAL/") }
        if (errorEntries.isEmpty()) return false

        return errorEntries.any { entry ->
            val isPureOffline = entry.contains("ERR_NAME_NOT_RESOLVED", ignoreCase = true) ||
                entry.contains("ERR_INTERNET_DISCONNECTED", ignoreCase = true) ||
                entry.contains("ERR_NETWORK_CHANGED", ignoreCase = true) ||
                entry.contains("Unable to resolve host", ignoreCase = true)
            !isPureOffline
        }
    }

    internal fun sanitizeLog(raw: String): String {
        return raw
            .replace(Regex("""\+\d{8,15}"""), "+[REDACTED_PHONE]")
            .replace(
                Regex("""(?i)\b(cookie|authorization|token|password|secret)\s*[:=]\s*[^\s;,&\n]+"""),
                "$1=[REDACTED]"
            )
    }

    private fun deviceSummary(): String {
        return "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) • ${Build.MANUFACTURER} ${Build.MODEL}"
    }

    private fun isOnline(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun postReport(
        endpointUrl: String,
        version: String,
        device: String,
        sanitizedLog: String
    ): Boolean {
        return runCatching {
            val payload = JSONObject().apply {
                put("version", version)
                put("device", device)
                put("log", sanitizedLog)
            }.toString()

            val conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            try {
                conn.outputStream.use { os ->
                    os.write(payload.toByteArray(Charsets.UTF_8))
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    Log.w(TAG, "Report endpoint returned HTTP $code")
                }
                code in 200..299
            } finally {
                conn.disconnect()
            }
        }.onFailure {
            Log.w(TAG, "No se pudo enviar reporte automático: ${it.message}")
        }.getOrDefault(false)
    }

    private fun sha256Hex(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
