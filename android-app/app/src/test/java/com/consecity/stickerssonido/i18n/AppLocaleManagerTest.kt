package com.consecity.stickerssonido.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLocaleManagerTest {

    @Test
    fun `espanol es el idioma por defecto y hay 9 idiomas principales`() {
        assertEquals("es", AppLocaleManager.DEFAULT_TAG)
        assertEquals("es", AppLocaleManager.LANGUAGES.first().tag)
        assertEquals(9, AppLocaleManager.LANGUAGES.size)
        val tags = AppLocaleManager.LANGUAGES.map { it.tag }
        assertTrue(tags.containsAll(listOf("es", "en", "pt", "fr", "de", "it", "ja", "ko", "zh-CN")))
    }
}
