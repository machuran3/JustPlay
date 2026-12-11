package com.justplay.pos.infrastructure.cloud

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
