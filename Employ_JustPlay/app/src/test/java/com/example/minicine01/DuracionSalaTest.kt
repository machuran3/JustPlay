package com.example.minicine01

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DuracionSalaTest {
    @Test
    fun interpretaMinutosYDuracionesConSeparadores() {
        assertEquals(7200L, parsearDuracionSalaEnSegundos("120"))
        assertEquals(7200L, parsearDuracionSalaEnSegundos("2:00"))
        assertEquals(4830L, parsearDuracionSalaEnSegundos("1:20:30"))
        assertEquals(90000L, parsearDuracionSalaEnSegundos("25:00"))
    }

    @Test
    fun rechazaDuracionesVaciasIncompletasOFueraDeRango() {
        for (texto in listOf("", "2:", ":30", "1::30", "0", "1:60", "1:20:60", "2147483647:00")) {
            assertNull(texto, parsearDuracionSalaEnSegundos(texto))
        }
    }
}
