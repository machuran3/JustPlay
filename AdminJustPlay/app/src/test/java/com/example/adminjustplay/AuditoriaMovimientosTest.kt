package com.example.adminjustplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditoriaMovimientosTest {
    private val venta = AuditoriaEvento(
        accion = "VENTA_DESCUENTO",
        stockAnterior = 5,
        stockActual = 4,
        codigoProducto = "123",
        elemento = "Agua",
        usuarioNombre = "María",
        usuarioId = "id-maria",
        timestamp = 200
    )

    @Test
    fun alertaSoloCuandoUnaVentaDejaElStockExactamenteEnCuatro() {
        assertTrue(venta.esAlertaStock)
        assertFalse(venta.copy(accion = "AJUSTE_STOCK").esAlertaStock)
        assertFalse(venta.copy(accion = "ENTRADA").esAlertaStock)
        assertFalse(venta.copy(stockAnterior = 6).esAlertaStock)
        assertFalse(venta.copy(stockActual = 3).esAlertaStock)
        assertFalse(venta.copy(stockAnterior = null).esAlertaStock)
    }

    @Test
    fun losFiltrosCombinanCodigoResponsableTipoYFecha() {
        val filtros = FiltrosMovimientos("123", "id-maria", "UMBRAL", 200, 300)
        assertTrue(filtros.incluye(venta))
        assertFalse(filtros.incluye(venta.copy(usuarioId = "otra-emp")))
        assertFalse(filtros.incluye(venta.copy(codigoProducto = "321")))
        assertFalse(filtros.incluye(venta.copy(timestamp = 300)))
        assertFalse(filtros.incluye(venta.copy(timestamp = 199)))
        assertFalse(filtros.incluye(venta.copy(accion = "AJUSTE_STOCK")))
    }

    @Test
    fun lasEntradasRechazanCantidadInvalidaOSaldoFueraDeRango() {
        assertEquals(4L, saldoTrasEntrada(0, 4))
        assertEquals(Int.MAX_VALUE.toLong(), saldoTrasEntrada(Int.MAX_VALUE - 1L, 1))
        assertNull(saldoTrasEntrada(Int.MAX_VALUE.toLong(), 1))
        assertNull(saldoTrasEntrada(Long.MAX_VALUE, 1))
        assertNull(saldoTrasEntrada(-1, 3))
        assertNull(saldoTrasEntrada(4, 0))
    }
}
