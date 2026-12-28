package com.consecity.stickerssonido.debug

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Registro circular en memoria para diagnosticar eventos y errores desde la app. */
object AppErrorLog {
    private const val MAX_ENTRIES = 60
    private val lock = Any()
    private val entries = ArrayDeque<String>(MAX_ENTRIES)

    private val _logText = MutableStateFlow("")
    val logText: StateFlow<String> = _logText

    private val _errorCount = MutableStateFlow(0)
    val errorCount: StateFlow<Int> = _errorCount

    private fun now(): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    fun i(tag: String, message: String) {
        append("[${now()}] [INFO/$tag] $message", isError = false)
        Log.i("StickersDebug/$tag", message)
    }

    fun e(tag: String, message: String, error: Throwable? = null) {
        val detail = if (error != null) formatThrowable(error) else ""
        val line = buildString {
            append("[${now()}] [ERROR/$tag] $message")
            if (detail.isNotBlank()) {
                append('\n').append(detail)
            }
        }
        append(line, isError = true)
        Log.e("StickersDebug/$tag", message, error)
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            _logText.value = ""
            _errorCount.value = 0
        }
    }

    private fun append(entry: String, isError: Boolean) {
        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(entry)
            _logText.value = entries.joinToString("\n\n")
            if (isError) {
                _errorCount.value = _errorCount.value + 1
            }
        }
    }

    private fun formatThrowable(t: Throwable): String = buildString {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 4) {
            val prefix = if (depth == 0) "  -> " else "  causa: "
            append(prefix).append(cur::class.java.simpleName)
            if (!cur.message.isNullOrBlank()) {
                append(": ").append(cur.message)
            }
            val appFrames = cur.stackTrace
                .filter { it.className.startsWith("com.consecity.") }
                .take(4)
            if (appFrames.isNotEmpty()) {
                append('\n')
                appFrames.forEach { f ->
                    append("     en ").append(f.className.substringAfterLast('.'))
                        .append('.').append(f.methodName)
                        .append('(').append(f.fileName ?: "?").append(':').append(f.lineNumber).append(")\n")
                }
            } else {
                append('\n')
            }
            cur = cur.cause
            depth++
        }
    }.trimEnd()
}
