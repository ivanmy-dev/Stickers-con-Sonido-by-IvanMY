package com.consecity.stickerssonido.media

import android.content.Context
import java.io.File
import java.util.UUID

/** Gestiona carpetas temporales de trabajo y vista previa dentro de cacheDir. */
object TempWorkDir {

    private const val ROOT_DIR = "sticker_work"
    private const val PREVIEW_NAME = "active_preview.mp4"

    fun rootDir(context: Context): File = File(context.cacheDir, ROOT_DIR).apply {
        if (!exists()) mkdirs()
    }

    fun create(context: Context): File {
        val dir = File(rootDir(context), UUID.randomUUID().toString())
        dir.mkdirs()
        return dir
    }

    fun previewFile(context: Context): File = File(rootDir(context), PREVIEW_NAME)

    fun purgePreview(context: Context) {
        File(rootDir(context), PREVIEW_NAME).delete()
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
