package com.consecity.stickerssonido.sticker

import android.content.Context
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import java.io.File

/** Ejecuta el binario FFmpeg incluido en youtubedl-android. */
object FfmpegRunner {

    private const val TAG = "FfmpegRunner"

    data class RunResult(val exitCode: Int, val output: String)

    fun resolveBinaryAndEnv(context: Context): Pair<File, Map<String, String>> {
        FFmpeg.getInstance().init(context)

        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val noBackupBase = File(context.noBackupFilesDir, "youtubedl-android")
        val packagesDir = File(noBackupBase, "packages")

        val binary = File(nativeDir, "libffmpeg.so")
        if (!binary.exists()) {
            throw IllegalStateException("No se encontró libffmpeg.so en ${nativeDir.absolutePath}")
        }

        val libDirs = listOfNotNull(
            File(packagesDir, "ffmpeg/usr/lib").takeIf { it.exists() }?.absolutePath,
            File(packagesDir, "python/usr/lib").takeIf { it.exists() }?.absolutePath,
            nativeDir.takeIf { it.exists() }?.absolutePath
        ).distinct()

        val env = mutableMapOf<String, String>()
        if (libDirs.isNotEmpty()) {
            val prev = System.getenv("LD_LIBRARY_PATH")
            val joined = libDirs.joinToString(File.pathSeparator)
            env["LD_LIBRARY_PATH"] = if (prev.isNullOrBlank()) joined else "$joined${File.pathSeparator}$prev"
        }
        return binary to env
    }

    fun execute(context: Context, args: List<String>): RunResult {
        val (binary, env) = resolveBinaryAndEnv(context)
        val cmd = listOf(binary.absolutePath) + args
        Log.d(TAG, "Exec: ${cmd.joinToString(" ")}")

        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        pb.environment().putAll(env)
        val proc = pb.start()
        val output = proc.inputStream.bufferedReader().use { it.readText() }
        val code = proc.waitFor()
        if (code != 0) {
            Log.w(TAG, "FFmpeg exit=$code\n$output")
        }
        return RunResult(code, output)
    }
}
