package com.justplay.pos.infrastructure.security

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OperatorStatusTest {
    @Test
    fun detectaElVetoPorIdSinDescargarElPerfilNiElPin() = runBlocking {
        val paths = ConcurrentLinkedQueue<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/presencia_usuarios/") { exchange ->
            val path = exchange.requestURI.path
            paths.add(path)
            val body = when (path.substringAfterLast('/')) {
                "app.json" -> """"Employ_JustPlay""""
                "nombre.json" -> """"Ana""""
                "bloqueado.json" -> if (path.contains("/1234abcd/")) "true" else "false"
                "motivoBloqueo.json" -> """"Suspendida por Admin""""
                else -> null
            }
            if (body == null) {
                exchange.sendResponseHeaders(404, -1)
                exchange.close()
            } else {
                val bytes = body.toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
        val dir = createTempDirectory("justplay-operator").toFile()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val servicio = DeviceSecurityService("http://127.0.0.1:${server.address.port}", configDir = dir, scope = scope)
            servicio.seleccionarOperador("1234abcd")
            assertTrue(servicio.operador.value?.vetado == true)
            assertEquals("Suspendida por Admin", servicio.operador.value?.motivo)
            assertFailsWith<UnauthorizedException> { servicio.validateAuthGuard() }
            // The names are identical, so the stable ID must decide which operator is barred.
            servicio.seleccionarOperador("9876fedc")
            assertFalse(servicio.operador.value?.vetado == true)
            assertEquals("9876fedc", servicio.operador.value?.id)
            assertEquals("Ana", servicio.auditActor())
            assertTrue(paths.all { it.substringAfterLast('/') in setOf("app.json", "nombre.json", "bloqueado.json", "motivoBloqueo.json") })
        } finally {
            scope.cancel()
            server.stop(0)
            dir.deleteRecursively()
        }
    }
}
