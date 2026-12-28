package com.consecity.stickerssonido.sticker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StickerConverterTest {

    @Test
    fun `buildScaleFilter centers crop by default`() {
        val vf = StickerConverter.buildScaleFilter(512, FitMode.RECORTAR, 1.0f, 0.0f, 0.0f)
        assertTrue(vf.contains("scale=512:512:force_original_aspect_ratio=increase"))
        assertTrue(vf.contains("crop=512:512:(iw-512)*0.5000:(ih-512)*0.5000"))
    }

    @Test
    fun `buildScaleFilter applies zoom and pan offsets`() {
        val vf = StickerConverter.buildScaleFilter(512, FitMode.RECORTAR, 1.5f, -1.0f, 1.0f)
        assertTrue(vf.contains("scale=768:768:force_original_aspect_ratio=increase"))
        assertTrue(vf.contains("crop=512:512:(iw-512)*0.0000:(ih-512)*1.0000"))
    }

    @Test
    fun `buildScaleFilter supports zoomed contain mode`() {
        val vf = StickerConverter.buildScaleFilter(512, FitMode.AJUSTAR, 1.5f, 0.5f, -0.5f)
        assertTrue(vf.contains("scale=768:768:force_original_aspect_ratio=decrease"))
        assertTrue(vf.contains("pad=max(iw\\,512):max(ih\\,512)"))
        assertTrue(vf.contains("crop=512:512:(iw-512)*0.7500:(ih-512)*0.2500"))
    }

    @Test
    fun `buildScaleFilter supports exact normalized 1to1 cropRect`() {
        val rect = com.consecity.stickerssonido.ui.NormalizedCropRect(0.1f, 0.2f, 0.5f, 0.5f)
        val vf = StickerConverter.buildScaleFilter(512, FitMode.RECORTAR, cropRect = rect)
        assertTrue(vf.contains("crop=max(2\\,trunc(iw*0.5000/2)*2):max(2\\,trunc(ih*0.5000/2)*2):trunc(iw*0.1000):trunc(ih*0.2000)"))
        assertTrue(vf.contains("scale=512:512:flags=lanczos"))
    }

    @Test
    fun `buildWhatsAppExif omits sound-sha256 when muted`() {
        val exif = WebpExifHelper.buildWhatsAppExif("Pack", "Autor", null)
        val json = String(exif, 26, exif.size - 26, Charsets.UTF_8)
        assertFalse(json.contains("sound-sha256"))
        assertTrue(json.contains("Pack"))
    }
}
