package com.consecity.stickerssonido.media

import android.content.Context
import java.io.File
import java.util.Locale
import java.util.UUID

/** Gestiona carpetas temporales de trabajo y vista previa dentro de cacheDir. */
object TempWorkDir {

    private const val ROOT_DIR = "sticker_work"
    private const val PREVIEW_NAME = "active_preview.mp4"
    private const val IMAGE_PREVIEW_PREFIX = "active_preview_img."

    fun rootDir(context: Context): File = File(context.cacheDir, ROOT_DIR).apply {
        if (!exists()) mkdirs()
    }

    fun create(context: Context): File {
        val dir = File(rootDir(context), UUID.randomUUID().toString())
        dir.mkdirs()
        return dir
    }

    fun previewFile(context: Context): File = File(rootDir(context), PREVIEW_NAME)

    fun imagePreviewFile(context: Context, ext: String): File {
        val cleanExt = ext.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "").ifBlank { "jpg" }
        return File(rootDir(context), "$IMAGE_PREVIEW_PREFIX$cleanExt")
    }

    fun purgePreview(context: Context) {
        File(rootDir(context), PREVIEW_NAME).delete()
        val root = File(context.cacheDir, ROOT_DIR)
        if (root.exists()) {
            root.listFiles()?.forEach { f ->
                if (f.isFile && f.name.startsWith(IMAGE_PREVIEW_PREFIX)) {
                    f.delete()
                }
            }
        }
    }

    inline fun <T> withTempDir(context: Context, block: (File) -> T): T {
        val dir = create(context)
        return try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    fun purgeAll(context: Context) {
        File(context.cacheDir, ROOT_DIR).deleteRecursively()
    }

    fun cacheBytes(context: Context): Long {
        val root = File(context.cacheDir, ROOT_DIR)
        if (!root.exists()) return 0L
        return root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
