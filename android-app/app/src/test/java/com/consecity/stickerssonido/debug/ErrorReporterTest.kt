package com.consecity.stickerssonido.debug

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorReporterTest {

    @Test
    fun sanitizeLog_redactsPhonesAndTokens() {
        val raw = "Error pairing +56912345678 cookie=secret_abc123 token=xyz999"
        val clean = ErrorReporter.sanitizeLog(raw)
        assertFalse(clean.contains("56912345678"))
        assertFalse(clean.contains("secret_abc123"))
        assertFalse(clean.contains("xyz999"))
        assertTrue(clean.contains("+[REDACTED_PHONE]"))
        assertTrue(clean.contains("cookie=[REDACTED]"))
        assertTrue(clean.contains("token=[REDACTED]"))
    }

    @Test
    fun shouldAutoReport_filtersPureInfoAndOfflineErrors() {
        assertFalse(ErrorReporter.shouldAutoReport("[12:00:00] [INFO/WAConsole] L85: ok"))
        assertFalse(
            ErrorReporter.shouldAutoReport(
                "[12:00:00] [ERROR/WAWebView] Error mainFrame (-2): net::ERR_NAME_NOT_RESOLVED"
            )
        )
        assertTrue(
            ErrorReporter.shouldAutoReport(
                "[12:00:00] [ERROR/Sticker] Error creando sticker\n  -> IllegalStateException: boom"
            )
        )
    }
}
