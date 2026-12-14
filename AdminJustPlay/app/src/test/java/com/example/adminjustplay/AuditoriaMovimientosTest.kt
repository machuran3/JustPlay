package com.example.adminjustplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditoriaMovimientosTest {
    @Test
    fun unaEdicionMixtaSeEncuentraPorStockPorEdicionYPorCualquieraDeSusCodigos() {
        val evento = AuditoriaEvento(
            accion = "MIGRACION_CODIGO", stockAnterior = 0, stockActual = 2,
            codigoProducto = "B-002", codigosRelacionados = listOf("B-001", "EMP-47"),
            camposModificados = setOf("codigo_barras", "nombre")
        )
        assertTrue(FiltrosMovimientos(producto = "B-001", tipo = "CODIGOS").incluye(evento))
        assertTrue(FiltrosMovimientos(producto = "EMP-47", tipo = "EDICIONES").incluye(evento))
        assertTrue(FiltrosMovimientos(producto = "B-002", tipo = "AJUSTES").incluye(evento))
        assertFalse(FiltrosMovimientos(tipo = "VENTAS").incluye(evento))
    }

    @Test
    fun losCambiosGuardanValoresAnterioresRealesYNoMarcanUnPrecioIgual() {
        val cambios = cambiosProducto(
            mapOf("nombre" to "Agua", "codigo_empresa" to "001", "precio_unitario" to 5L),
            mapOf("nombre" to "Agua mineral", "codigo_empresa" to "002", "precio_unitario" to 5.0, "fecha_actualizacion" to "hoy")
        )
        assertEquals(setOf("nombre", "codigo_empresa"), cambios.keys)
        assertEquals(mapOf("anterior" to "001", "nuevo" to "002"), cambios["codigo_empresa"])
    }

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
    fun unaVentaDeCincoACuatroSeMuestraComoCualquierOtraVenta() {
        val filtro = FiltrosMovimientos(tipo = "VENTAS")
        assertTrue(filtro.incluye(venta))
        assertTrue(filtro.incluye(venta.copy(stockAnterior = 9, stockActual = 8)))
        assertEquals(-1L, venta.variacionStock)
        assertEquals(2L, venta.copy(accion = "ENTRADA", stockAnterior = 0, stockActual = 2).variacionStock)
    }

    @Test
    fun sePuedeBuscarUnaEdicionPorLaTerminalQueLaRegistro() {
        val evento = AuditoriaEvento(accion = "EDICION", dispositivo = "Caja norte", terminalId = "POS-PC-NORTE")
        assertTrue(FiltrosMovimientos(responsable = "caja norte", tipo = "EDICIONES").incluye(evento))
        assertTrue(FiltrosMovimientos(responsable = "POS-PC-NORTE", tipo = "EDICIONES").incluye(evento))
    }

    @Test
    fun losFiltrosCombinanCodigoResponsableTipoYFecha() {
        val filtros = FiltrosMovimientos("123", "id-maria", "VENTAS", 200, 300)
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
