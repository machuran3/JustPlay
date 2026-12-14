package com.justplay.pos.infrastructure.cloud

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.justplay.pos.core.interfaces.ICloudSyncService
import com.justplay.pos.core.interfaces.ILocalStorage
import com.justplay.pos.core.models.PaymentMethod
import com.justplay.pos.core.models.Product
import com.justplay.pos.core.models.SaleTransaction
import com.justplay.pos.core.models.SyncStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.justplay.pos.infrastructure.security.DeviceSecurityService
import java.util.concurrent.TimeUnit

class FirebaseSyncService(
    private var baseUrl: String = "https://justplay-a081e-default-rtdb.firebaseio.com",
    private val securityService: DeviceSecurityService? = null
) : ICloudSyncService {

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val _syncStatusFlow = MutableStateFlow(SyncStatus.ONLINE_SYNCED)
    override val syncStatusFlow: StateFlow<SyncStatus> = _syncStatusFlow.asStateFlow()

    fun updateBaseUrl(newUrl: String) {
        baseUrl = newUrl.removeSuffix("/")
    }

    override suspend fun isPosAuthorized(): Boolean = withContext(Dispatchers.IO) {
        try {
            // Verificar si el dispositivo fue revocado o si el servicio global está deshabilitado
            if (securityService != null && (!securityService.ventasPermitidas || !securityService.identity.isAuthorized ||
                    securityService.isDeviceRevokedFlow.value || securityService.operador.value?.vetado == true)) {
                return@withContext false
            }

            val request = Request.Builder()
                .url("$baseUrl/config_pos/habilitado.json")
                .header("X-App-Version", "1.0.0")
                .header("X-Device-Id", securityService?.identity?.deviceId ?: "POS-PC-UNKNOWN")
                .header("X-Session-Token", securityService?.identity?.sessionToken ?: "")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string()?.trim()
                    if (body == "false") {
                        return@withContext false
                    }
                }
                true
            }
        } catch (_: Exception) {
            true // En caso de fallo de red en modo offline, permitir ventas locales
        }
    }

    override suspend fun syncSale(sale: SaleTransaction): Boolean = withContext(Dispatchers.IO) {
        try {
            securityService?.validateAuthGuard("/registros")

            if (!isPosAuthorized()) {
                _syncStatusFlow.value = SyncStatus.ERROR
                return@withContext false
            }
            _syncStatusFlow.value = SyncStatus.SYNCING

            val esSala = sale.destinationType == "SALA" && sale.targetRoomName != null
            val tipoRegistro = if (esSala) "Consumo" else "Venta Directa"
            val nombreElem = if (esSala) "Consumo ${sale.targetRoomName}" else "Venta Mostrador POS"

            val metodoPagoStr = when (sale.paymentMethod) {
                PaymentMethod.EFECTIVO -> "Efectivo"
                PaymentMethod.QR -> "QR"
                PaymentMethod.MIXTO -> "Mixto (💵 ${sale.cashReceived} Bs | 📱 ${sale.qrAmount} Bs)"
            }

            val actualCash = when (sale.paymentMethod) {
                PaymentMethod.EFECTIVO -> sale.totalAmount
                PaymentMethod.QR -> 0.0
                PaymentMethod.MIXTO -> sale.cashReceived
            }
            val actualQR = when (sale.paymentMethod) {
                PaymentMethod.EFECTIVO -> 0.0
                PaymentMethod.QR -> sale.totalAmount
                PaymentMethod.MIXTO -> sale.qrAmount
            }

            // 1. Estructurar el objeto exactamente compatible con RegistroEntry de JustPlay / AdminJustPlay
            val payload = mapOf(
                "idFirebase" to sale.id,
                "tipo" to tipoRegistro,
                "nombreElemento" to nombreElem,
                "cliente" to sale.clientName,
                "celular" to (sale.clientPhone ?: "S/N"),
                "fechaHora" to sale.dateTime,
                "pedidos" to sale.formattedSummary,
                "totalCobrado" to sale.totalAmount,
                "metodoPago" to metodoPagoStr,
                "montoEfectivo" to actualCash,
                "montoQR" to actualQR,
                "creadoPor" to sale.operatorName,
                "creadoPorId" to sale.operatorId,
                "dispositivo" to securityService?.identity?.deviceId,
                "comprobanteUri" to sale.receiptImageUrl,
                "eliminado" to false,
                "cantidadVolantes" to 0
            )
            when (prepararRegistroVenta(sale.id, payload)) {
                EstadoVenta.CONFIRMADA -> {
                    _syncStatusFlow.value = SyncStatus.ONLINE_SYNCED
                    return@withContext true
                }
                EstadoVenta.PENDIENTE -> Unit
                null -> error("No se pudo preparar la venta ${sale.id} en auditoría")
            }

            // A legacy sale may already have reached Firebase before its local sync flag was saved.
            val legacyRecorded = if (sale.id.startsWith("VENTA_PC_V2_")) false else {
                val previous = Request.Builder().url("$baseUrl/registros/${sale.id}.json").get().build()
                client.newCall(previous).execute().use { response ->
                    check(response.isSuccessful) { "No se pudo verificar la venta ${sale.id}" }
                    response.body?.string()?.trim().let { !it.isNullOrEmpty() && it != "null" }
                }
            }
            if (!legacyRecorded) {
                val amounts = sale.items.groupBy { it.product.barcode }
                    .mapValues { (_, items) -> items.sumOf { it.quantity } }
                check(adjustStockAudited(amounts, sale.id, sale.operatorName, "Venta POS", venta = sale) != null) {
                    "No se pudo confirmar el inventario para ${sale.id}"
                }
            }

            val records = mapOf(
                "registros/${sale.id}" to payload,
                "auditoria_registros/${sale.id}/pendienteInventario" to false
            )
            val request = Request.Builder().url("$baseUrl/.json")
                .patch(gson.toJson(records).toRequestBody(jsonMediaType)).build()
            val success = client.newCall(request).execute().use { it.isSuccessful }
            _syncStatusFlow.value = if (success) SyncStatus.ONLINE_SYNCED else SyncStatus.OFFLINE_SAVED
            success
        } catch (e: Exception) {
            e.printStackTrace()
            _syncStatusFlow.value = SyncStatus.OFFLINE_SAVED
            false
        }
    }

    private enum class EstadoVenta { PENDIENTE, CONFIRMADA }

    private fun prepararRegistroVenta(id: String, venta: Map<String, Any?>): EstadoVenta? {
        val url = "$baseUrl/auditoria_registros/$id.json"
        repeat(6) {
            val get = Request.Builder().url(url).header("X-Firebase-ETag", "true").get().build()
            val (etag, existente) = client.newCall(get).execute().use { response ->
                if (!response.isSuccessful) return null
                val token = response.header("ETag") ?: return null
                token to gson.fromJson(response.body?.string(), com.google.gson.JsonElement::class.java)
                    ?.takeUnless { it.isJsonNull }?.asJsonObject
            }
            if (existente != null) {
                return if (existente.get("pendienteInventario")?.asBoolean == true) EstadoVenta.PENDIENTE
                else EstadoVenta.CONFIRMADA
            }
            val pendiente = venta + ("pendienteInventario" to true)
            val put = Request.Builder().url(url).header("if-match", etag)
                .put(gson.toJson(pendiente).toRequestBody(jsonMediaType)).build()
            val status = client.newCall(put).execute().use { it.code }
            if (status in 200..299) return EstadoVenta.PENDIENTE
            if (status != 412) return null
        }
        return null
    }

    override suspend fun emitQrValidationRequest(
        saleId: String,
        tipo: String,
        salaId: Int?,
        salaNombre: String,
        cliente: String,
        montoTotal: Double,
        montoEfectivo: Double,
        montoQR: Double,
        metodoPago: String
    ): String = withContext(Dispatchers.IO) {
        val solicitudId = "SOL_QR_${System.currentTimeMillis()}"
        val payload = mapOf(
            "id" to solicitudId,
            "saleId" to saleId,
            "tipo" to tipo,
            "salaId" to salaId,
            "salaNombre" to salaNombre,
            "cliente" to cliente,
            "montoTotal" to montoTotal,
            "montoEfectivo" to montoEfectivo,
            "montoQR" to montoQR,
            "metodoPago" to metodoPago,
            "estado" to "PENDIENTE",
            "timestamp" to System.currentTimeMillis()
        )
        val jsonBody = gson.toJson(payload).toRequestBody(jsonMediaType)
        val request = Request.Builder()
            .url("$baseUrl/solicitudes_pago_qr/$solicitudId.json")
            .put(jsonBody)
            .build()
        client.newCall(request).execute().close()
        solicitudId
    }

    override suspend fun checkQrValidationStatus(solicitudId: String): Map<String, Any?>? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("$baseUrl/solicitudes_pago_qr/$solicitudId.json")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val bodyStr = response.body?.string() ?: return@withContext null
                if (bodyStr == "null" || bodyStr.isEmpty()) return@withContext null
                val mapType = object : TypeToken<Map<String, Any?>>() {}.type
                gson.fromJson<Map<String, Any?>>(bodyStr, mapType)
            }
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun cancelQrValidationRequest(solicitudId: String) = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("$baseUrl/solicitudes_pago_qr/$solicitudId.json")
                .delete()
                .build()
            client.newCall(request).execute().close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override suspend fun fetchCatalogFromCloud(): List<Product>? = withContext(Dispatchers.IO) {
        try {
            securityService?.validateAuthGuard("/productos_catalogo")

            val request = Request.Builder()
                .url("$baseUrl/productos_catalogo.json")
                .header("X-App-Version", "1.0.0")
                .header("X-Device-Id", securityService?.identity?.deviceId ?: "POS-PC-UNKNOWN")
                .header("X-Session-Token", securityService?.identity?.sessionToken ?: "")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext null
                }

                val bodyStr = response.body?.string() ?: return@withContext null
                if (bodyStr == "null" || bodyStr.isEmpty()) {
                    return@withContext emptyList()
                }

                val mapType = object : TypeToken<Map<String, Map<String, Any>>>() {}.type
                val map: Map<String, Map<String, Any>> = gson.fromJson(bodyStr, mapType) ?: emptyMap()

                val products = mutableListOf<Product>()
                for ((barcode, data) in map) {
                    val name = data["nombre"] as? String ?: data["name"] as? String ?: "Producto $barcode"
                    val category = data["categoria"] as? String ?: data["category"] as? String ?: "General"
                    val unitPrice = (data["precio_unitario"] as? Number)?.toDouble()
                        ?: (data["unitPrice"] as? Number)?.toDouble() ?: 0.0
                    val costPrice = (data["costo_compra"] as? Number)?.toDouble()
                        ?: (data["costPrice"] as? Number)?.toDouble() ?: 0.0
                    val stock = (data["stock_actual"] as? Number)?.toInt()
                        ?: (data["currentStock"] as? Number)?.toInt() ?: 0
                    val minStock = (data["stock_minimo_alerta"] as? Number)?.toInt()
                        ?: (data["minStockAlert"] as? Number)?.toInt() ?: 5
                    val active = data["activo"] as? Boolean ?: data["active"] as? Boolean ?: true
                    val unitOfMeasure = data["unidad_medida"] as? String ?: data["unitOfMeasure"] as? String ?: "Unidad"
                    val lastUpdated = data["fecha_actualizacion"] as? String ?: ""
                    val gramaje = data["gramaje"] as? String ?: ""
                    val codigoEmpresa = data["codigo_empresa"] as? String

                    products.add(
                        Product(
                            barcode = barcode,
                            name = name,
                            gramaje = gramaje,
                            companyCode = codigoEmpresa,
                            category = category,
                            unitPrice = unitPrice,
                            costPrice = costPrice,
                            currentStock = stock,
                            minStockAlert = minStock,
                            active = active,
                            unitOfMeasure = unitOfMeasure,
                            lastUpdated = lastUpdated
                        )
                    )
                }
                products
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override suspend fun pushProductToCloud(product: Product, includeStock: Boolean, expectedStock: Int?): Boolean = withContext(Dispatchers.IO) {
        try {
            val security = securityService ?: return@withContext false
            if (includeStock && product.currentStock < 0) return@withContext false

            val url = "$baseUrl/productos_catalogo/${product.barcode}.json"
            val (etag, before) = client.newCall(
                Request.Builder().url(url).header("X-Firebase-ETag", "true").get().build()
            ).execute().use { response ->
                if (!response.isSuccessful) return@withContext false
                val revision = response.header("ETag") ?: return@withContext false
                revision to gson.fromJson(response.body?.string(), com.google.gson.JsonElement::class.java)
                    ?.takeUnless { it.isJsonNull }?.asJsonObject
            }
            // A metadata replay must never recreate a product that another terminal deleted.
            if (before == null && (!includeStock || expectedStock != null)) return@withContext false
            val stockBefore = (before?.get("stock_actual") ?: before?.get("currentStock"))?.asInt ?: 0
            if (expectedStock != null && expectedStock != stockBefore) return@withContext false
            val stockAfter = if (includeStock) product.currentStock else stockBefore
            // Older queued edits have no baseline, so they cannot replace the live stock.
            if (before != null && includeStock && expectedStock == null && stockAfter != stockBefore) return@withContext false
            lateinit var escribirCampos: Map<String, Any>
            val autorizado = security.verifyInventoryPermission { permiso ->
                escribirCampos = if (before == null || permiso.editarProducto) camposProducto(product)
                    else mapOf("fecha_actualizacion" to product.lastUpdated)
                when {
                    before == null -> permiso.crearProducto
                    includeStock -> permiso.ajustarStock
                    else -> permiso.editarProducto
                }
            }
            if (!autorizado) return@withContext false

            val payload = before?.deepCopy() ?: com.google.gson.JsonObject()
            escribirCampos.forEach { (field, value) -> payload.add(field, gson.toJsonTree(value)) }
            if (includeStock) payload.addProperty("stock_actual", stockAfter)
            val operador = security.operador.value
            val request = Request.Builder().url(url).header("if-match", etag)
                .put(gson.toJson(payload).toRequestBody(jsonMediaType)).build()
            val success = client.newCall(request).execute().use { response -> response.isSuccessful }
            if (success) registrarCambioCatalogo(security, operador, product.barcode, before, payload, stockBefore, stockAfter)
            success
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun camposProducto(product: Product): Map<String, Any> = mapOf(
        "codigo_barras" to product.barcode,
        "nombre" to product.name,
        "gramaje" to product.gramaje,
        "categoria" to product.category,
        "precio_unitario" to product.unitPrice,
        "costo_compra" to product.costPrice,
        "stock_minimo_alerta" to product.minStockAlert,
        "activo" to product.active,
        "unidad_medida" to product.unitOfMeasure,
        "fecha_actualizacion" to product.lastUpdated
    ) + product.companyCode?.let { mapOf("codigo_empresa" to it.trim()) }.orEmpty()

    override suspend fun renameProductInCloud(
        original: Product, updated: Product, includeStock: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val security = securityService ?: return@withContext false
        try {
            val url = "$baseUrl/productos_catalogo.json"
            val (etag, catalogo) = client.newCall(
                Request.Builder().url(url).header("X-Firebase-ETag", "true").get().build()
            ).execute().use { respuesta ->
                if (!respuesta.isSuccessful) return@withContext false
                val revision = respuesta.header("ETag") ?: return@withContext false
                val nodo = gson.fromJson(respuesta.body?.string(), com.google.gson.JsonElement::class.java)
                    ?.takeIf { it.isJsonObject }?.asJsonObject ?: return@withContext false
                revision to nodo
            }
            if (catalogo.has(updated.barcode)) return@withContext false
            val registrado = catalogo.getAsJsonObject(original.barcode) ?: return@withContext false
            val saldo = (registrado.get("stock_actual") ?: registrado.get("currentStock"))?.asInt ?: 0
            if (includeStock && (saldo != original.currentStock || updated.currentStock < 0)) return@withContext false
            if (!security.verifyInventoryPermission {
                    it.editarProducto && it.crearProducto && it.eliminarProducto && (!includeStock || it.ajustarStock)
                }) return@withContext false

            val anterior = registrado.deepCopy().apply { addProperty("codigo_barras", original.barcode) }
            val operador = security.operador.value
            camposProducto(updated).forEach { (key, value) -> registrado.add(key, gson.toJsonTree(value)) }
            if (includeStock) registrado.addProperty("stock_actual", updated.currentStock)
            catalogo.remove(original.barcode)
            catalogo.add(updated.barcode, registrado)
            val request = Request.Builder().url(url).header("if-match", etag)
                .put(gson.toJson(catalogo).toRequestBody(jsonMediaType)).build()
            val confirmado = client.newCall(request).execute().use { it.isSuccessful }
            if (confirmado) registrarCambioCatalogo(security, operador, updated.barcode, anterior, registrado,
                saldo, if (includeStock) updated.currentStock else saldo)
            confirmado
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun deleteProductFromCloud(barcode: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val security = securityService ?: return@withContext false
            if (!security.verifyInventoryPermission { it.eliminarProducto }) return@withContext false
            val operador = security.operador.value

            val url = "$baseUrl/productos_catalogo/$barcode.json"
            val lectura = Request.Builder().url(url).header("X-Firebase-ETag", "true").get().build()
            val (etag, producto) = client.newCall(lectura).execute().use { response ->
                if (!response.isSuccessful) return@withContext false
                val revision = response.header("ETag") ?: return@withContext false
                val encontrado = gson.fromJson(response.body?.string(), com.google.gson.JsonElement::class.java)
                    ?.takeIf { it.isJsonObject }?.asJsonObject ?: return@withContext false
                revision to encontrado
            }
            val entradas = producto.getAsJsonObject("entradas_inventario")
            if (entradas != null) {
                val archivo = Request.Builder().url("$baseUrl/entradas_inventario.json").get().build()
                val archivadas = client.newCall(archivo).execute().use { response ->
                    if (!response.isSuccessful) return@withContext false
                    gson.fromJson(response.body?.string(), com.google.gson.JsonElement::class.java)
                        ?.takeIf { it.isJsonObject }?.asJsonObject ?: return@withContext false
                }
                val faltaArchivar = entradas.entrySet().any { (id, entrada) ->
                    val archivada = archivadas.getAsJsonObject(id)
                    archivada == null || entrada.asJsonObject.entrySet().any { (campo, valor) ->
                        campo != "timestamp" && archivada.get(campo) != valor
                    }
                }
                if (faltaArchivar) return@withContext false
            }
            val request = Request.Builder()
                .url(url)
                .header("if-match", etag)
                .delete()
                .build()

            val success = client.newCall(request).execute().use { response ->
                response.isSuccessful
            }

            if (success) {
                val saldo = (producto.get("stock_actual") ?: producto.get("currentStock"))?.asInt ?: 0
                registrarCambioCatalogo(security, operador, barcode, producto, null, saldo, 0)
            }
            success
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun registrarCambioCatalogo(
        security: DeviceSecurityService,
        operador: com.justplay.pos.infrastructure.security.OperadorPOS?,
        barcode: String,
        antes: com.google.gson.JsonObject?,
        despues: com.google.gson.JsonObject?,
        stockAntes: Int,
        stockDespues: Int
    ) {
        fun dato(producto: com.google.gson.JsonObject?, campo: String): String {
            val alternativo = when (campo) {
                "nombre" -> "name"
                "precio_unitario" -> "unitPrice"
                "categoria" -> "category"
                "costo_compra" -> "costPrice"
                "stock_minimo_alerta" -> "minStockAlert"
                "unidad_medida" -> "unitOfMeasure"
                "activo" -> "active"
                else -> null
            }
            val valor = (producto?.get(campo) ?: alternativo?.let { producto?.get(it) })
                ?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive ?: return ""
            return when {
                valor.isBoolean -> if (valor.asBoolean) "Sí" else "No"
                valor.isNumber -> valor.asBigDecimal.stripTrailingZeros().toPlainString()
                else -> valor.asString
            }
        }
        val cambios = buildMap {
            if (antes != null && despues != null) {
                val campos = listOf("codigo_barras", "codigo_empresa", "nombre", "gramaje", "categoria",
                    "precio_unitario", "costo_compra", "stock_minimo_alerta", "unidad_medida", "activo")
                for (campo in campos) {
                    val previo = dato(antes, campo).ifEmpty { if (campo == "codigo_barras") barcode else "" }
                    val nuevo = dato(despues, campo).ifEmpty { if (campo == "codigo_barras") barcode else "" }
                    if (previo != nuevo) put(campo, mapOf("anterior" to previo, "nuevo" to nuevo))
                }
            }
        }
        val tipo = when {
            antes == null -> "CREACION"
            despues == null -> "ELIMINACION"
            "codigo_barras" in cambios || "codigo_empresa" in cambios -> "MIGRACION_CODIGO"
            stockAntes != stockDespues -> "AJUSTE_STOCK"
            cambios.isNotEmpty() -> "EDICION"
            else -> return
        }
        val id = java.util.UUID.randomUUID().toString()
        val ahora = java.util.Date()
        val producto = despues ?: antes
        val evento = gson.toJsonTree(mapOf(
            "id" to id,
            "tipo_operacion" to tipo,
            "codigo_barras" to barcode,
            "nombre_producto" to dato(producto, "nombre").ifEmpty { "Producto $barcode" },
            "categoria" to dato(producto, "categoria"),
            "stock_anterior" to stockAntes,
            "stock_nuevo" to stockDespues,
            "usuario_nombre" to operador?.nombre,
            "terminal_id" to security.identity.deviceId,
            "usuario_id" to operador?.id,
            "usuario_rol" to "POS Desktop",
            "dispositivo_modelo" to security.identity.pcName,
            "fecha_hora" to java.text.SimpleDateFormat("dd/MM/yyyy HH:mm:ss", java.util.Locale.getDefault()).format(ahora),
            "timestamp" to ahora.time,
            "cambios" to cambios
        )).asJsonObject
        publicarMovimientos(mapOf(id to evento))
    }

    override suspend fun fetchBasePrices(): Map<String, Double> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("$baseUrl/config_precios.json")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyMap()
                val body = response.body?.string() ?: return@withContext emptyMap()
                if (body == "null" || body.isBlank()) return@withContext emptyMap()

                val mapType = object : TypeToken<Map<String, Any>>() {}.type
                val rawMap: Map<String, Any> = gson.fromJson(body, mapType) ?: emptyMap()
                val result = mutableMapOf<String, Double>()
                for ((k, v) in rawMap) {
                    val d = (v as? Number)?.toDouble() ?: v.toString().toDoubleOrNull()
                    if (d != null) {
                        result[k] = d
                    }
                }
                result
            }
        } catch (e: Exception) {
            e.printStackTrace()
            emptyMap()
        }
    }

    override suspend fun adjustInventory(barcode: String, quantitySold: Int, movementId: String): Int? =
        adjustStock(mapOf(barcode to quantitySold), movementId)?.get(barcode)

    override suspend fun adjustStock(amounts: Map<String, Int>, movementId: String): Map<String, Int>? =
        adjustStockAudited(amounts, movementId, securityService?.auditActor() ?: "POS Desktop", "Movimiento de sala")

    private suspend fun adjustStockAudited(
        amounts: Map<String, Int>, movementId: String, actor: String, origen: String, venta: SaleTransaction? = null
    ): Map<String, Int>? = withContext(Dispatchers.IO) {
            if (amounts.isEmpty()) return@withContext emptyMap()
            securityService?.validateAuthGuard("/productos_catalogo")
            val lineasPorProducto = venta?.items.orEmpty().groupBy { it.product.barcode }
            val single = amounts.keys.singleOrNull()
            val url = if (single == null) "$baseUrl/productos_catalogo.json"
                else "$baseUrl/productos_catalogo/$single.json"

            repeat(6) {
                val request = Request.Builder().url(url).header("X-Firebase-ETag", "true").get().build()
                val (etag, node) = client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    val token = response.header("ETag") ?: return@withContext null
                    val data = gson.fromJson(response.body?.string(), com.google.gson.JsonElement::class.java)
                        ?.takeUnless { it.isJsonNull }?.asJsonObject
                        ?: return@withContext null
                    token to data
                }
                val stockByBarcode = mutableMapOf<String, Int>()
                val auditoria = mutableMapOf<String, com.google.gson.JsonObject>()
                var changed = false
                for ((barcode, quantity) in amounts) {
                    val product = if (single != null) node else node.getAsJsonObject(barcode) ?: return@withContext null
                    val stock = (product.get("stock_actual") ?: product.get("currentStock"))?.asInt
                        ?: return@withContext null
                    val movements = product.getAsJsonObject("movimientos_pos") ?: com.google.gson.JsonObject().also {
                        product.add("movimientos_pos", it)
                    }
                    val anterior = movements.get(movementId)
                    val auditId = "$movementId-$barcode"
                    if (anterior != null) {
                        stockByBarcode[barcode] = stock
                        if (anterior.isJsonObject) auditoria[auditId] = anterior.asJsonObject
                        continue
                    }
                    val updated = stock.toLong() - quantity
                    if (updated !in 0L..Int.MAX_VALUE.toLong()) return@withContext null
                    stockByBarcode[barcode] = updated.toInt()
                    product.addProperty("stock_actual", updated)
                    val ahora = java.util.Date()
                    val lineas = lineasPorProducto[barcode].orEmpty()
                    val evento = gson.toJsonTree(mapOf(
                        "id" to auditId,
                        "tipo_operacion" to if (quantity < 0) "DEVOLUCION_STOCK" else "VENTA_DESCUENTO",
                        "codigo_barras" to barcode,
                        "nombre_producto" to (product.get("nombre")?.takeIf { it.isJsonPrimitive }?.asString ?: barcode),
                        "stock_anterior" to stock,
                        "stock_nuevo" to updated,
                        "usuario_nombre" to actor,
                        "usuario_id" to (if (venta != null) venta.operatorId else securityService?.operador?.value?.id),
                        "cantidad" to kotlin.math.abs(quantity.toLong()),
                        "precio_unitario" to lineas.map { it.product.unitPrice }.distinct().singleOrNull(),
                        "importe" to lineas.takeIf { it.isNotEmpty() }?.sumOf { it.subtotal },
                        "usuario_rol" to "POS Desktop",
                        "dispositivo_modelo" to securityService?.identity?.pcName,
                        "terminal_id" to securityService?.identity?.deviceId,
                        "fecha_hora" to java.text.SimpleDateFormat("dd/MM/yyyy HH:mm:ss", java.util.Locale.getDefault()).format(ahora),
                        "fecha_venta" to venta?.dateTime,
                        "timestamp" to ahora.time,
                        "referencia" to movementId,
                        "detalles" to origen
                    )).asJsonObject
                    movements.add(movementId, evento)
                    auditoria[auditId] = evento
                    changed = true
                }
                if (!changed) {
                    val publicada = publicarMovimientos(auditoria)
                    return@withContext stockByBarcode.takeIf { publicada || venta == null }
                }

                val put = Request.Builder().url(url).header("if-match", etag)
                    .put(gson.toJson(node).toRequestBody(jsonMediaType)).build()
                val result = client.newCall(put).execute().use { it.code }
                if (result in 200..299) {
                    val publicada = publicarMovimientos(auditoria)
                    return@withContext stockByBarcode.takeIf { publicada || venta == null }
                }
                if (result != 412) return@withContext null
            }
            null
        }

    private fun publicarMovimientos(eventos: Map<String, com.google.gson.JsonObject>): Boolean {
        if (eventos.isEmpty()) return true
        val request = Request.Builder().url("$baseUrl/auditoria_productos.json")
            .patch(gson.toJson(eventos).toRequestBody(jsonMediaType)).build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) System.err.println("No se pudo sincronizar auditoría de inventario (${response.code}).")
                response.isSuccessful
            }
        } catch (error: java.io.IOException) {
            System.err.println("No se pudo sincronizar auditoría de inventario: ${error.message}")
            false
        }
    }

    override suspend fun syncPendingOfflineSales(localStorage: ILocalStorage): Int = withContext(Dispatchers.IO) {
        var syncedCount = 0
        try {
            val pendingSales = localStorage.getUnsyncedSales()
            for (sale in pendingSales) {
                val ok = syncSale(sale)
                if (ok) {
                    localStorage.markSaleAsSynced(sale.id)
                    syncedCount++
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        syncedCount
    }
}
