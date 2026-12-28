package com.consecity.stickerssonido.sticker

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WebpExifHelperTest {

    private fun makeMinimalStillWebp(): ByteArray {
        val vp8Payload = byteArrayOf(0x10, 0x00, 0x00, 0x9d.toByte(), 0x01, 0x2a, 0x01, 0x00, 0x01, 0x00)
        val body = ByteArrayOutputStream()
        body.write("WEBP".toByteArray(Charsets.US_ASCII))
        body.write("VP8 ".toByteArray(Charsets.US_ASCII))
        body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(vp8Payload.size).array())
        body.write(vp8Payload)
        val bodyBytes = body.toByteArray()
        val riff = ByteBuffer.allocate(8 + bodyBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        riff.put("RIFF".toByteArray(Charsets.US_ASCII))
        riff.putInt(bodyBytes.size)
        riff.put(bodyBytes)
        return riff.array()
    }

    private fun parseRiffChunks(webpBytes: ByteArray): List<Pair<String, ByteArray>> {
        val out = mutableListOf<Pair<String, ByteArray>>()
        var off = 12
        val le = ByteBuffer.wrap(webpBytes).order(ByteOrder.LITTLE_ENDIAN)
        while (off + 8 <= webpBytes.size) {
            val tag = String(webpBytes, off, 4, Charsets.US_ASCII)
            val len = le.getInt(off + 4)
            out.add(tag to webpBytes.copyOfRange(off + 8, off + 8 + len))
            off += 8 + len + (len and 1)
        }
        return out
    }

    @Test
    fun injectWhatsAppExif_addsVp8xFlagAndWaJson() {
        val audio = "fake-ogg-opus-bytes".toByteArray()
        val sha = WebpExifHelper.sha256Base64(audio)
        val rawWebp = makeMinimalStillWebp()

        val tagged = WebpExifHelper.injectWhatsAppExif(
            webpBytes = rawWebp,
            side = 512,
            packName = "Mi Paquete",
            publisher = "Yo",
            soundSha256 = sha
        )

        assertEquals("RIFF", String(tagged, 0, 4, Charsets.US_ASCII))
        assertEquals("WEBP", String(tagged, 8, 4, Charsets.US_ASCII))

        val chunks = parseRiffChunks(tagged)
        val vp8x = chunks.firstOrNull { it.first == "VP8X" }?.second
        assertTrue(vp8x != null && (vp8x[0].toInt() and 0x08) != 0)

        val exif = chunks.firstOrNull { it.first == "EXIF" }?.second
        assertTrue(exif != null && exif.size > 26)
        assertEquals(0x4d.toByte(), exif!![0])
        assertEquals(0x4d.toByte(), exif[1])

        val be = ByteBuffer.wrap(exif, 0, 26).order(ByteOrder.BIG_ENDIAN)
        assertEquals(0x5741.toShort(), be.getShort(10))
        val jsonLen = be.getInt(14)
        val jsonText = String(exif, 26, jsonLen, Charsets.UTF_8)
        val json = JSONObject(jsonText)
        assertEquals(sha, json.getString("sound-sha256"))
        assertEquals("Mi Paquete", json.getString("sticker-pack-name"))
        assertEquals("Yo", json.getString("sticker-pack-publisher"))
        assertEquals(WebpExifHelper.packIdFor("Mi Paquete", "Yo"), json.getString("sticker-pack-id"))
    }
}
