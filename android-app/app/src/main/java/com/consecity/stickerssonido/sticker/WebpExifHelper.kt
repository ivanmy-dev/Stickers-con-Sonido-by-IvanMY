package com.consecity.stickerssonido.sticker

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

/** Inyecta metadata EXIF de WhatsApp (tag 0x5741 "WA") y hash sound-sha256 en WebP. */
object WebpExifHelper {

    data class RiffChunk(val fourcc: String, var data: ByteArray)

    fun sha256Base64(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return java.util.Base64.getEncoder().encodeToString(digest)
    }

    fun packIdFor(packName: String, publisher: String): String {
        if (packName.isBlank() && publisher.isBlank()) return UUID.randomUUID().toString()
        val h = MessageDigest.getInstance("SHA-256")
            .digest("stickers-con-sonido|$packName|$publisher".toByteArray(Charsets.UTF_8))
        val hex = h.take(16).joinToString("") { "%02x".format(it) }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20, 32)}"
    }

    fun buildWhatsAppExif(packName: String, publisher: String, soundSha256: String?): ByteArray {
        val cleanPack = packName.trim().take(128)
        val cleanPub = publisher.trim().take(128)
        val hasSound = !soundSha256.isNullOrBlank()
        val meta = JSONObject().apply {
            put("sticker-pack-id", packIdFor(cleanPack, cleanPub))
            if (cleanPack.isNotEmpty()) put("sticker-pack-name", cleanPack)
            if (cleanPub.isNotEmpty()) put("sticker-pack-publisher", cleanPub)
            put("emojis", JSONArray().put(if (hasSound) "🔊" else "😀"))
            if (hasSound) put("sound-sha256", soundSha256)
        }
        val jsonBytes = meta.toString().toByteArray(Charsets.UTF_8)
        val out = ByteArray(26 + jsonBytes.size)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        // Encabezado TIFF big-endian + entrada IFD0 única para tag 0x5741 ("WA")
        out[0] = 0x4d; out[1] = 0x4d; out[2] = 0x00; out[3] = 0x2a
        buf.putInt(4, 8)
        buf.putShort(8, 1)
        buf.putShort(10, 0x5741.toShort())
        buf.putShort(12, 7) // UNDEFINED
        buf.putInt(14, jsonBytes.size)
        buf.putInt(18, 26)
        buf.putInt(22, 0)
        System.arraycopy(jsonBytes, 0, out, 26, jsonBytes.size)
        return out
    }

    fun injectWhatsAppExif(
        webpBytes: ByteArray,
        side: Int,
        packName: String,
        publisher: String,
        soundSha256: String?
    ): ByteArray {
        val chunks = readChunks(webpBytes).filter { it.fourcc != "EXIF" }.toMutableList()
        val existingVp8x = chunks.firstOrNull { it.fourcc == "VP8X" }
        if (existingVp8x != null && existingVp8x.data.isNotEmpty()) {
            val copy = existingVp8x.data.copyOf()
            copy[0] = (copy[0].toInt() or 0x08).toByte()
            existingVp8x.data = copy
        } else {
            // Still VP8/VP8L without VP8X header -> prepend VP8X with EXIF (+ alpha if VP8L/ALPH)
            val hasAlpha = chunks.any { it.fourcc == "ALPH" || it.fourcc == "VP8L" }
            val vp8x = ByteArray(10)
            vp8x[0] = (0x08 or if (hasAlpha) 0x10 else 0).toByte()
            writeU24LE(vp8x, 4, side - 1)
            writeU24LE(vp8x, 7, side - 1)
            chunks.add(0, RiffChunk("VP8X", vp8x))
        }

        val exif = buildWhatsAppExif(packName, publisher, soundSha256)
        chunks.add(RiffChunk("EXIF", exif))

        val body = ByteArrayOutputStream()
        body.write("WEBP".toByteArray(Charsets.US_ASCII))
        for (c in chunks) {
            body.write(makeChunk(c.fourcc, c.data))
        }
        val bodyBytes = body.toByteArray()

        val riff = ByteArray(8 + bodyBytes.size)
        riff[0] = 'R'.code.toByte()
        riff[1] = 'I'.code.toByte()
        riff[2] = 'F'.code.toByte()
        riff[3] = 'F'.code.toByte()
        ByteBuffer.wrap(riff, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(bodyBytes.size)
        System.arraycopy(bodyBytes, 0, riff, 8, bodyBytes.size)
        return riff
    }

    private fun readChunks(bytes: ByteArray): List<RiffChunk> {
        require(bytes.size >= 12) { "Archivo WebP inválido (muy corto)" }
        val sigRiff = String(bytes, 0, 4, Charsets.US_ASCII)
        val sigWebp = String(bytes, 8, 4, Charsets.US_ASCII)
        require(sigRiff == "RIFF" && sigWebp == "WEBP") { "El archivo generado no es WebP válido" }

        val out = mutableListOf<RiffChunk>()
        var off = 12
        val le = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (off + 8 <= bytes.size) {
            val fourcc = String(bytes, off, 4, Charsets.US_ASCII)
            val len = le.getInt(off + 4)
            val end = off + 8 + len
            if (len < 0 || end > bytes.size) break
            out.add(RiffChunk(fourcc, bytes.copyOfRange(off + 8, end)))
            off = end + (len and 1)
        }
        return out
    }

    private fun makeChunk(fourcc: String, data: ByteArray): ByteArray {
        val pad = data.size and 1
        val out = ByteArray(8 + data.size + pad)
        val cc = fourcc.toByteArray(Charsets.US_ASCII)
        System.arraycopy(cc, 0, out, 0, 4)
        ByteBuffer.wrap(out, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size)
        System.arraycopy(data, 0, out, 8, data.size)
        return out
    }

    private fun writeU24LE(arr: ByteArray, offset: Int, value: Int) {
        arr[offset] = (value and 0xFF).toByte()
        arr[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        arr[offset + 2] = ((value ushr 16) and 0xFF).toByte()
    }
}
