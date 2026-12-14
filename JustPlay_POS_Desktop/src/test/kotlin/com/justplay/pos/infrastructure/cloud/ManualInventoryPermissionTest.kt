package com.justplay.pos.infrastructure.cloud

import com.google.gson.JsonParser
import com.justplay.pos.core.models.Product
import com.justplay.pos.infrastructure.persistence.SqliteLocalStorage
import com.justplay.pos.infrastructure.security.DeviceSecurityService
import com.justplay.pos.ui.components.parseRoomDurationMinutes
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManualInventoryPermissionTest {
    @Test
    fun manualWritesCheckTheCurrentGrantAndRejectStaleStock() = runBlocking {
        val inventario = AtomicBoolean(false)
        val configDisponible = AtomicBoolean(true)
        val puedeEditar = AtomicBoolean(false)
        val autorizada = AtomicBoolean(true)
        val auditado = AtomicReference<com.google.gson.JsonObject>()
        val producto = AtomicReference("""{"nombre":"Agua","stock_actual":13,"precio_unitario":5}""")
        val servidor = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        servidor.createContext("/") { exchange ->
            val ruta = exchange.requestURI.path
            val metodo = exchange.requestMethod
            val (status, body) = when {
                metodo == "GET" && ruta == "/config_pos.json" ->
                    if (configDisponible.get()) 200 to """{"permitir_todas_las_pc":false,"permisos_trabajadores":{"editar_producto":${puedeEditar.get()}}}"""
                    else 503 to null
                metodo == "GET" && ruta.startsWith("/terminales_pos/") ->
                    200 to """{"autorizado":${autorizada.get()},"ventasHabilitadas":false,"inventarioHabilitado":${inventario.get()}}"""
                metodo == "GET" && ruta.startsWith("/presencia_usuarios/1234abcd/") -> 200 to when (ruta.substringAfterLast('/')) {
                    "nombre.json" -> """"María""""
                    "app.json" -> """"EmployJustPlay""""
                    "bloqueado.json" -> "false"
                    else -> "null"
                }
                metodo == "GET" && ruta == "/productos_catalogo/A.json" -> {
                    exchange.responseHeaders.set("ETag", "\"producto\"")
                    200 to producto.get()
                }
                metodo == "PUT" && ruta == "/productos_catalogo/A.json" -> {
                    val body = exchange.requestBody.bufferedReader().use { it.readText() }
                    if (exchange.requestHeaders.getFirst("If-Match") != "\"producto\"") 412 to null
                    else {
                        producto.set(body)
                        200 to null
                    }
                }
                metodo == "DELETE" && ruta == "/productos_catalogo/A.json" -> {
                    producto.set("null")
                    200 to null
                }
                ruta == "/auditoria_productos.json" -> {
                    val cuerpo = exchange.requestBody.bufferedReader().use { it.readText() }
                    auditado.set(JsonParser.parseString(cuerpo).asJsonObject.entrySet().single().value.asJsonObject)
                    200 to null
                }
                else -> 404 to null
            }
            if (body == null) exchange.sendResponseHeaders(status, -1)
            else {
                val bytes = body.toByteArray()
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            exchange.close()
        }
        servidor.start()
        val dir = createTempDirectory("justplay-inventario").toFile()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val url = "http://127.0.0.1:${servidor.address.port}"
            val seguridad = DeviceSecurityService(url, configDir = dir, scope = scope)
            val servicio = FirebaseSyncService(url, seguridad)
            val cambio = Product("A", "Nombre editado", unitPrice = 6.0, currentStock = 12)
            fun saldo() = JsonParser.parseString(producto.get()).asJsonObject["stock_actual"].asInt

            assertFalse(servicio.pushProductToCloud(cambio, expectedStock = 13))
            assertEquals(13, saldo())
            inventario.set(true)
            assertFalse(servicio.pushProductToCloud(cambio, expectedStock = 14))
            assertFalse(servicio.pushProductToCloud(cambio))
            assertTrue(servicio.pushProductToCloud(cambio, expectedStock = 13))
            assertEquals(12, saldo())
            assertEquals("Agua", JsonParser.parseString(producto.get()).asJsonObject["nombre"].asString)

            puedeEditar.set(true)
            assertTrue(servicio.pushProductToCloud(cambio.copy(name = "Edición por terminal"), includeStock = false))
            val desdeTerminal = auditado.get()
            assertEquals("EDICION", desdeTerminal["tipo_operacion"].asString)
            assertEquals(seguridad.identity.deviceId, desdeTerminal["terminal_id"].asString)
            assertNull(desdeTerminal["usuario_nombre"])
            seguridad.seleccionarOperador("1234abcd")
            assertTrue(seguridad.permisosInventarioActuales()?.editarProducto == true)
            assertFalse(seguridad.isDeviceRevokedFlow.value)
            assertFalse(servicio.isPosAuthorized())
            assertTrue(servicio.pushProductToCloud(cambio.copy(companyCode = "AB-001"), includeStock = false))
            assertEquals("AB-001", JsonParser.parseString(producto.get()).asJsonObject["codigo_empresa"].asString)
            val evento = auditado.get()
            assertEquals("MIGRACION_CODIGO", evento["tipo_operacion"].asString)
            assertEquals("María", evento["usuario_nombre"].asString)
            assertEquals("1234abcd", evento["usuario_id"].asString)
            assertEquals("AB-001", evento["cambios"].asJsonObject["codigo_empresa"].asJsonObject["nuevo"].asString)
            assertEquals("Edición por terminal", evento["cambios"].asJsonObject["nombre"].asJsonObject["anterior"].asString)
            assertEquals(12, evento["stock_anterior"].asInt)
            assertEquals(12, evento["stock_nuevo"].asInt)
            assertEquals(12, saldo())

            autorizada.set(false)
            assertFalse(servicio.pushProductToCloud(cambio, includeStock = false))
            assertTrue(seguridad.isDeviceRevokedFlow.value)
            autorizada.set(true)
            configDisponible.set(false)
            assertFalse(servicio.pushProductToCloud(cambio.copy(currentStock = 11), expectedStock = 12))
            assertEquals(12, saldo())
            configDisponible.set(true)
            inventario.set(false)
            assertFalse(servicio.deleteProductFromCloud("A"))
            assertEquals(12, saldo())
        } finally {
            scope.cancel()
            servidor.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun authoritativeCacheDropsProductsThatNoLongerExist() = runBlocking {
        val dir = createTempDirectory("justplay-catalogo").toFile()
        try {
            val storage = SqliteLocalStorage(dir)
            storage.cacheProducts(listOf(Product("A", "Agua", unitPrice = 5.0)))
            storage.cacheProducts(listOf(Product("B", "Refresco", unitPrice = 6.0, companyCode = "001-B")), replace = true)
            val product = SqliteLocalStorage(dir).getCachedProducts().single()
            assertEquals("B", product.barcode)
            assertEquals("001-B", product.companyCode)
            storage.cacheProducts(emptyList(), replace = true)
            assertTrue(SqliteLocalStorage(dir).getCachedProducts().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unassignedReservationDoesNotStartAnHourTimer() {
        assertEquals(0, parseRoomDurationMinutes("Tiempo por asignar"))
        assertEquals(0, parseRoomDurationMinutes(""))
        assertEquals(60, parseRoomDurationMinutes("1:00"))
        assertEquals(45, parseRoomDurationMinutes("45"))
    }
}
