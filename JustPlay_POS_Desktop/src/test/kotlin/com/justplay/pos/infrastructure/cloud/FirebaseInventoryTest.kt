package com.justplay.pos.infrastructure.cloud

import com.google.gson.JsonParser
import com.justplay.pos.core.models.CartItem
import com.justplay.pos.core.models.PaymentMethod
import com.justplay.pos.core.models.Product
import com.justplay.pos.core.models.SaleTransaction
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull

class FirebaseInventoryTest {
    @Test
    fun retriesConflictsAndAppliesEachMovementOnlyOnce() = runBlocking {
        val value = AtomicReference("""{"A":{"stock_actual":8},"B":{"stock_actual":4}}""")
        val puts = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/productos_catalogo.json") { exchange ->
            when (exchange.requestMethod) {
                "GET" -> {
                    val body = value.get().toByteArray()
                    exchange.responseHeaders.set("ETag", "\"catalog-${puts.get()}\"")
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
                "PUT" -> {
                    val request = exchange.requestBody.bufferedReader().use { it.readText() }
                    val attempt = puts.incrementAndGet()
                    if (exchange.requestHeaders.getFirst("If-Match") != "\"catalog-${attempt - 1}\"") {
                        exchange.sendResponseHeaders(400, -1)
                    } else if (attempt == 1) {
                        // Another checkout moved one unit before the conditional write.
                        value.set("""{"A":{"stock_actual":7},"B":{"stock_actual":4}}""")
                        exchange.sendResponseHeaders(412, -1)
                    } else {
                        value.set(request)
                        exchange.sendResponseHeaders(200, -1)
                    }
                    exchange.close()
                }
                else -> {
                    exchange.sendResponseHeaders(405, -1)
                    exchange.close()
                }
            }
        }
        server.createContext("/auditoria_productos.json") { exchange ->
            exchange.requestBody.close()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        try {
            val service = FirebaseSyncService("http://127.0.0.1:${server.address.port}")
            val amounts = mapOf("A" to 2, "B" to 1)
            val expected = mapOf("A" to 5, "B" to 3)
            assertEquals(expected, service.adjustStock(amounts, "venta-1"))
            assertEquals(expected, service.adjustStock(amounts, "venta-1"))
            assertNull(service.adjustStock(mapOf("A" to 2, "B" to 4), "venta-2"))
            assertEquals(2, puts.get())
            assertEquals(5, JsonParser.parseString(value.get()).asJsonObject
                .getAsJsonObject("A").get("stock_actual").asInt)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun failedPublicationLeavesAnAuditableSaleAndRetryDoesNotDeductAgain() =
        comprobarVentaConReintento("María", "1234abcd")

    @Test
    fun saleWithoutEmployeeIdIsRecordedUnderTheTerminal() =
        comprobarVentaConReintento("Caja norte", null)

    private fun comprobarVentaConReintento(responsable: String, empleadoId: String?) = runBlocking {
        val audit = AtomicReference("null")
        val product = AtomicReference("""{"stock_actual":5}""")
        val deductions = AtomicInteger()
        val publications = AtomicInteger()
        val movimientoAuditado = AtomicReference<com.google.gson.JsonObject>()
        val id = "VENTA_PC_V2_prueba"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val method = exchange.requestMethod
            val path = exchange.requestURI.path
            val body = when {
                method == "GET" && path == "/config_pos/habilitado.json" -> "true"
                method == "GET" && path == "/auditoria_registros/$id.json" -> audit.get()
                method == "GET" && path == "/productos_catalogo/A.json" -> product.get()
                else -> null
            }
            if (body != null) {
                exchange.responseHeaders.set("ETag", "\"revision\"")
                val bytes = body.toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            } else {
                val request = exchange.requestBody.bufferedReader().use { it.readText() }
                val status = when {
                    method == "PUT" && path == "/auditoria_registros/$id.json" -> {
                        audit.set(request)
                        200
                    }
                    method == "PUT" && path == "/productos_catalogo/A.json" -> {
                        if (audit.get() == "null") {
                            409
                        } else {
                            product.set(request)
                            deductions.incrementAndGet()
                            200
                        }
                    }
                    method == "PATCH" && path == "/auditoria_productos.json" -> {
                        val movimientos = JsonParser.parseString(request).asJsonObject
                        movimientoAuditado.set(movimientos.entrySet().single().value.asJsonObject)
                        200
                    }
                    method == "PATCH" && path == "/.json" -> {
                        if (publications.incrementAndGet() == 1) {
                            503
                        } else {
                            val record = JsonParser.parseString(audit.get()).asJsonObject
                            record.addProperty("pendienteInventario", false)
                            audit.set(record.toString())
                            200
                        }
                    }
                    else -> 404
                }
                exchange.sendResponseHeaders(status, -1)
                exchange.close()
            }
        }
        server.start()
        try {
            val servicio = FirebaseSyncService("http://127.0.0.1:${server.address.port}")
            val venta = SaleTransaction(
                id, "11/12/2026 09:30", listOf(CartItem(Product("A", "Agua", unitPrice = 5.0), 1)),
                5.0, PaymentMethod.EFECTIVO, operatorName = responsable, operatorId = empleadoId
            )
            assertFalse(servicio.syncSale(venta))
            assertTrue(JsonParser.parseString(audit.get()).asJsonObject["pendienteInventario"].asBoolean)
            assertTrue(servicio.syncSale(venta))
            assertTrue(servicio.syncSale(venta))
            assertEquals(1, deductions.get())
            assertEquals(5, movimientoAuditado.get()["stock_anterior"].asInt)
            assertEquals(4, movimientoAuditado.get()["stock_nuevo"].asInt)
            assertEquals(venta.operatorName, movimientoAuditado.get()["usuario_nombre"].asString)
            assertEquals(venta.operatorId, movimientoAuditado.get()["usuario_id"]?.asString)
            assertEquals(1, movimientoAuditado.get()["cantidad"].asInt)
            assertEquals(5.0, movimientoAuditado.get()["precio_unitario"].asDouble)
            assertEquals(5.0, movimientoAuditado.get()["importe"].asDouble)
            assertEquals(venta.dateTime, movimientoAuditado.get()["fecha_venta"].asString)
            assertNull(movimientoAuditado.get()["alerta_umbral"])
            assertEquals(2, publications.get())
            assertEquals(4, JsonParser.parseString(product.get()).asJsonObject["stock_actual"].asInt)
        } finally {
            server.stop(0)
        }
    }
}
