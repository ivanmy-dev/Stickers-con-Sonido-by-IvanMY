package com.consecity.stickerssonido.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun `normalizeVersion limpia prefijo v y sufijos`() {
        assertEquals("1.6.0", AppUpdater.normalizeVersion("v1.6.0"))
        assertEquals("1.7.2", AppUpdater.normalizeVersion(" V1.7.2+22 "))
        assertEquals("2.0.0", AppUpdater.normalizeVersion("v2.0.0-beta1"))
    }

    @Test
    fun `isNewerVersion detecta versiones mayores correctamente`() {
        assertTrue(AppUpdater.isNewerVersion("v1.6.1", "1.6.0"))
        assertTrue(AppUpdater.isNewerVersion("v1.7.0", "1.6.9"))
        assertTrue(AppUpdater.isNewerVersion("2.0", "1.9.9"))
        assertFalse(AppUpdater.isNewerVersion("v1.6.0", "1.6.0"))
        assertFalse(AppUpdater.isNewerVersion("v1.5.9", "1.6.0"))
    }

    @Test
    fun `isAllowedDownloadUrl solo acepta https de github`() {
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://github.com/ivanmy-dev/Stickers-con-Sonido-by-IvanMY/releases/download/v1.8.0/Stickers.apk"))
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset/1234/app.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("http://github.com/ivanmy-dev/app.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("https://evil.example.com/app.apk"))
    }
}
