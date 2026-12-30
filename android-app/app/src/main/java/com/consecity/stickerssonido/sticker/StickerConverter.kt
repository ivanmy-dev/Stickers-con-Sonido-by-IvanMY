package com.consecity.stickerssonido.sticker

import android.content.Context
import com.consecity.stickerssonido.ui.NormalizedCropRect
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

enum class FitMode { AJUSTAR, RECORTAR }

data class StickerResult(
    val webpBytes: ByteArray,
    val oggBytes: ByteArray,
    val side: Int,
    val isAnimated: Boolean,
    val durationSec: Double,
    val secondsAudio: Int,
    val fps: Int?,
    val quality: Int,
    val soundSha256: String?
) {
    val hasSound: Boolean get() = oggBytes.isNotEmpty()
}

/** Codifica video/imagen y audio en WebP (<= 1 MB) + Ogg/Opus compatibles con WhatsApp. */
object StickerConverter {

    const val MAX_STICKER_BYTES = 1_000_000
    private const val SAFE_WEBP_PRE_EXIF_BYTES = 960_000
    const val MAX_AUDIO_BYTES = 1_000_000

    private data class Preset(val side: Int, val fps: Int, val quality: Int)

    private val ANIMATED_PRESETS = listOf(
        Preset(512, 20, 75),
        Preset(512, 15, 65),
        Preset(384, 15, 65),
        Preset(384, 12, 55),
        Preset(320, 12, 55),
        Preset(256, 12, 50),
        Preset(256, 10, 40),
        Preset(192, 10, 35),
        Preset(160, 8, 30),
        Preset(128, 6, 25)
    )

    fun convertToSoundSticker(
        context: Context,
        visualFile: File,
        audioFile: File,
        workDir: File,
        startSec: Double,
        durationSec: Double,
        audioStartSec: Double = startSec,
        isStillImage: Boolean = false,
        fitMode: FitMode = FitMode.AJUSTAR,
        cropRect: NormalizedCropRect? = null,
        cropZoom: Float = 1.0f,
        cropOffsetX: Float = 0.0f,
        cropOffsetY: Float = 0.0f,
        muteAudio: Boolean = false,
        packName: String = "Stickers con Sonido",
        publisher: String = "by IvànMY",
        visualAlreadyTrimmed: Boolean = false,
        onStatus: (String) -> Unit = {}
    ): StickerResult {
        val dur = durationSec.coerceIn(0.5, 60.0)
        val vStart = if (visualAlreadyTrimmed) 0.0 else max(0.0, startSec)
        val aStart = if (visualAlreadyTrimmed && audioFile == visualFile) 0.0 else max(0.0, audioStartSec)

        // 1. Codificar audio Ogg/Opus 48 kHz mono <= 1 MB (si no está silenciado)
        val oggBytes: ByteArray
        val soundSha: String?
        val secondsAudio: Int
        if (muteAudio) {
            oggBytes = ByteArray(0)
            soundSha = null
            secondsAudio = 0
        } else {
            onStatus("Codificando audio Opus...")
            oggBytes = encodeOggOpus(context, audioFile, workDir, aStart, dur)
            soundSha = WebpExifHelper.sha256Base64(oggBytes)
            secondsAudio = max(1, dur.roundToInt())
        }

        // 2. Codificar sticker WebP <= 1 MB adaptando resolución/FPS/calidad si hace falta
        if (isStillImage) {
            onStatus("Generando sticker WebP fijo...")
            val rawWebp = encodeStillWebp(context, visualFile, workDir, fitMode, cropRect, cropZoom, cropOffsetX, cropOffsetY)
            val tagged = WebpExifHelper.injectWhatsAppExif(rawWebp, 512, packName, publisher, soundSha)
            if (tagged.size > MAX_STICKER_BYTES) {
                throw IllegalStateException("La imagen WebP supera 1 MB (${tagged.size / 1024} KB)")
            }
            return StickerResult(
                webpBytes = tagged,
                oggBytes = oggBytes,
                side = 512,
                isAnimated = false,
                durationSec = dur,
                secondsAudio = secondsAudio,
                fps = null,
                quality = 80,
                soundSha256 = soundSha
            )
        }

        // Elegir punto de partida inteligente según duración para no perder tiempo probando presets imposibles
        val startIdx = when {
            dur <= 4.0 -> 0
            dur <= 8.0 -> 1
            dur <= 15.0 -> 3
            dur <= 28.0 -> 5
            else -> 7
        }

        var lastSize = 0
        for (i in startIdx until ANIMATED_PRESETS.size) {
            val p = ANIMATED_PRESETS[i]
            onStatus("Codificando WebP (${p.side}px, ${p.fps} fps)...")
            val outWebp = File(workDir, "out_${p.side}_${p.fps}_${p.quality}.webp")
            val vf = buildVideoFilter(p.side, p.fps, fitMode, cropRect, cropZoom, cropOffsetX, cropOffsetY)
            val args = mutableListOf(
                "-y",
                "-ss", formatSec(vStart),
                "-t", formatSec(dur),
                "-i", visualFile.absolutePath,
                "-an",
                "-vf", vf,
                "-vcodec", "libwebp",
                "-lossless", "0",
                "-compression_level", "4",
                "-q:v", p.quality.toString(),
                "-loop", "0",
                "-preset", "default",
                outWebp.absolutePath
            )
            val res = FfmpegRunner.execute(context, args)
            if (res.exitCode != 0 || !outWebp.exists() || outWebp.length() == 0L) {
                throw IllegalStateException("FFmpeg no pudo codificar WebP: ${res.output.takeLast(300)}")
            }
            val rawBytes = outWebp.readBytes()
            outWebp.delete()
            lastSize = rawBytes.size
            if (rawBytes.size <= SAFE_WEBP_PRE_EXIF_BYTES) {
                val tagged = WebpExifHelper.injectWhatsAppExif(rawBytes, p.side, packName, publisher, soundSha)
                if (tagged.size <= MAX_STICKER_BYTES) {
                    return StickerResult(
                        webpBytes = tagged,
                        oggBytes = oggBytes,
                        side = p.side,
                        isAnimated = true,
                        durationSec = dur,
                        secondsAudio = secondsAudio,
                        fps = p.fps,
                        quality = p.quality,
                        soundSha256 = soundSha
                    )
                }
            }
        }

        throw IllegalStateException(
            "El sticker animado supera 1 MB incluso en calidad mínima (${lastSize / 1024} KB). " +
                "Recorta menos segundos o activa modo imagen fija."
        )
    }

    private fun encodeStillWebp(
        context: Context,
        imageFile: File,
        workDir: File,
        fitMode: FitMode,
        cropRect: NormalizedCropRect?,
        cropZoom: Float,
        cropOffsetX: Float,
        cropOffsetY: Float
    ): ByteArray {
        val qualities = listOf(85, 70, 50, 30)
        for (q in qualities) {
            val out = File(workDir, "still_$q.webp")
            val vf = buildScaleFilter(512, fitMode, cropZoom, cropOffsetX, cropOffsetY, cropRect)
            val res = FfmpegRunner.execute(
                context,
                listOf(
                    "-y",
                    "-i", imageFile.absolutePath,
                    "-vframes", "1",
                    "-vf", vf,
                    "-vcodec", "libwebp",
                    "-lossless", "0",
                    "-q:v", q.toString(),
                    out.absolutePath
                )
            )
            if (res.exitCode == 0 && out.exists() && out.length() > 0L) {
                val bytes = out.readBytes()
                out.delete()
                if (bytes.size <= SAFE_WEBP_PRE_EXIF_BYTES) return bytes
            }
        }
        throw IllegalStateException("No se pudo generar el sticker WebP de imagen fija")
    }

    private fun encodeOggOpus(
        context: Context,
        audioFile: File,
        workDir: File,
        startSec: Double,
        durationSec: Double
    ): ByteArray {
        val maxBps = ((0.88 * MAX_AUDIO_BYTES * 8.0) / durationSec).toInt().coerceIn(12_000, 32_000)
        val bitratesKbps = listOf(maxBps / 1000, 24, 16, 12).distinct().sortedDescending()

        for (kbps in bitratesKbps) {
            val outOgg = File(workDir, "audio_${kbps}k.ogg")
            val res = FfmpegRunner.execute(
                context,
                listOf(
                    "-y",
                    "-ss", formatSec(startSec),
                    "-t", formatSec(durationSec),
                    "-i", audioFile.absolutePath,
                    "-vn",
                    "-ac", "1",
                    "-ar", "48000",
                    "-c:a", "libopus",
                    "-b:a", "${kbps}k",
                    "-vbr", "on",
                    "-application", "voip",
                    outOgg.absolutePath
                )
            )
            if (res.exitCode != 0 || !outOgg.exists() || outOgg.length() == 0L) {
                val tail = res.output.takeLast(350)
                if (tail.contains("does not contain any stream", ignoreCase = true) ||
                    tail.contains("Output file does not contain", ignoreCase = true)
                ) {
                    throw IllegalStateException("El video/archivo seleccionado no contiene pista de audio.")
                }
                throw IllegalStateException("Error codificando audio Opus: $tail")
            }
            val bytes = outOgg.readBytes()
            outOgg.delete()
            if (bytes.size <= MAX_AUDIO_BYTES) return bytes
        }
        throw IllegalStateException("El audio supera 1 MB incluso a 12 kbps; elige un tramo más corto.")
    }

    private fun buildVideoFilter(
        side: Int,
        fps: Int,
        fitMode: FitMode,
        cropRect: NormalizedCropRect? = null,
        cropZoom: Float = 1.0f,
        cropOffsetX: Float = 0.0f,
        cropOffsetY: Float = 0.0f
    ): String {
        return "fps=$fps,${buildScaleFilter(side, fitMode, cropZoom, cropOffsetX, cropOffsetY, cropRect)}"
    }

    internal fun buildScaleFilter(
        side: Int,
        fitMode: FitMode,
        cropZoom: Float = 1.0f,
        cropOffsetX: Float = 0.0f,
        cropOffsetY: Float = 0.0f,
        cropRect: NormalizedCropRect? = null
    ): String {
        if (fitMode == FitMode.RECORTAR && cropRect != null) {
            val x = cropRect.x.coerceIn(0f, 0.95f)
            val y = cropRect.y.coerceIn(0f, 0.95f)
            val w = cropRect.w.coerceIn(0.05f, 1f - x)
            val h = cropRect.h.coerceIn(0.05f, 1f - y)
            val fx = String.format(Locale.US, "%.4f", x)
            val fy = String.format(Locale.US, "%.4f", y)
            val fw = String.format(Locale.US, "%.4f", w)
            val fh = String.format(Locale.US, "%.4f", h)
            return "crop=max(2\\,trunc(iw*$fw/2)*2):max(2\\,trunc(ih*$fh/2)*2):trunc(iw*$fx):trunc(ih*$fy)," +
                "scale=$side:$side:flags=lanczos,format=rgba"
        }
        val z = cropZoom.coerceIn(1.0f, 2.5f)
        val nx = ((cropOffsetX.coerceIn(-1.0f, 1.0f) + 1.0f) / 2.0f)
        val ny = ((cropOffsetY.coerceIn(-1.0f, 1.0f) + 1.0f) / 2.0f)
        val target = (side * z).roundToInt().coerceAtLeast(side)
        val fx = String.format(Locale.US, "%.4f", nx)
        val fy = String.format(Locale.US, "%.4f", ny)
        return when (fitMode) {
            FitMode.AJUSTAR -> {
                if (z <= 1.001f) {
                    "scale=$side:$side:force_original_aspect_ratio=decrease:flags=lanczos," +
                        "format=rgba,pad=$side:$side:(ow-iw)*$fx:(oh-ih)*$fy:color=0x00000000"
                } else {
                    "scale=$target:$target:force_original_aspect_ratio=decrease:flags=lanczos," +
                        "format=rgba,pad=max(iw\\,$side):max(ih\\,$side):(ow-iw)/2:(oh-ih)/2:color=0x00000000," +
                        "crop=$side:$side:(iw-$side)*$fx:(ih-$side)*$fy,format=rgba"
                }
            }
            FitMode.RECORTAR ->
                "scale=$target:$target:force_original_aspect_ratio=increase:flags=lanczos," +
                    "crop=$side:$side:(iw-$side)*$fx:(ih-$side)*$fy,format=rgba"
        }
    }

    private fun formatSec(sec: Double): String = String.format(Locale.US, "%.3f", max(0.0, sec))
}
