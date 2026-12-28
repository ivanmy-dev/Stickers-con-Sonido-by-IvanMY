package com.consecity.stickerssonido.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CountryCodePickerTest {

    @Test
    fun `combina codigo de pais por defecto Chile sin duplicarlo`() {
        assertEquals("+56912345678", CountryCodePicker.buildFullPhoneNumber("56", "912345678"))
        assertEquals("+56912345678", CountryCodePicker.buildFullPhoneNumber("56", "56912345678"))
        assertEquals("+56912345678", CountryCodePicker.buildFullPhoneNumber("56", "+56 9 1234 5678"))
    }

    @Test
    fun `respeta numero completo con + de otro pais`() {
        assertEquals("+5491123456789", CountryCodePicker.buildFullPhoneNumber("56", "+54 9 11 2345 6789"))
        assertEquals("+525512345678", CountryCodePicker.buildFullPhoneNumber("52", "55 1234 5678"))
    }
}
