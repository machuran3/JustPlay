package com.example.adminjustplay

import android.content.Context
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.MutableData
import com.google.firebase.database.Transaction

internal fun DatabaseReference.descontarStock(
    codigo: String,
    cantidad: Int,
    alTerminar: (anterior: Long?, actual: Long?) -> Unit
) {
    require(cantidad > 0)
    child("productos_catalogo").child(codigo).runTransaction(object : Transaction.Handler {
        override fun doTransaction(producto: MutableData): Transaction.Result {
            val stock = producto.child("stock_actual")
            val disponible = stock.getValue(Long::class.java) ?: producto.child("currentStock").getValue(Long::class.java) ?: 0L
            // La primera ejecución puede recibir una caché vacía; Firebase reintenta con el valor remoto.
            if (disponible < cantidad) return Transaction.success(producto)
            stock.value = disponible - cantidad
            producto.child("ultimo_descuento").value = movimiento
            return Transaction.success(producto)
        }

        private val movimiento = java.util.UUID.randomUUID().toString()

        override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
            val aplicado = error == null && committed &&
                snapshot?.child("ultimo_descuento")?.getValue(String::class.java) == movimiento
            val actual = if (aplicado) snapshot?.child("stock_actual")?.getValue(Long::class.java) else null
            alTerminar(actual?.plus(cantidad), actual)
        }
    }, false)
}

internal data class CambioProducto(
    val stockAnterior: Int,
    val stockNuevo: Int,
    val valoresAnteriores: Map<String, Any?>
)

internal fun DatabaseReference.guardarProductoConStock(
    campos: Map<String, Any>,
    stockNuevo: Int?,
    incremento: Int?,
    crear: Boolean,
    saldoEsperado: Int?,
    alTerminar: (CambioProducto?) -> Unit
) {
    runTransaction(object : Transaction.Handler {
        private var resultado: CambioProducto? = null

        override fun doTransaction(producto: MutableData): Transaction.Result {
            resultado = null
            val existe = producto.value != null
            if (crear == existe) return Transaction.success(producto)
            val stock = producto.child("stock_actual")
            val previo = stock.getValue(Int::class.java) ?: producto.child("currentStock").getValue(Int::class.java) ?: 0
            if (saldoEsperado != null && previo != saldoEsperado) return Transaction.success(producto)
            val cantidad = incremento?.let { previo.toLong() + it } ?: (stockNuevo ?: previo).toLong()
            if (cantidad !in 0L..Int.MAX_VALUE.toLong()) return Transaction.abort()
            val siguiente = cantidad.toInt()
            resultado = CambioProducto(previo, siguiente, campos.keys.associateWith { producto.child(it).value }
                .toMutableMap().apply { if (get("precio_unitario") == null) put("precio_unitario", producto.child("unitPrice").value) })
            for ((campo, valor) in campos) producto.child(campo).value = valor
            if (stockNuevo != null || incremento != null) stock.value = siguiente
            return Transaction.success(producto)
        }

        override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
            alTerminar(resultado.takeIf { error == null && committed })
        }
    }, false)
}

internal fun DatabaseReference.migrarCodigoProducto(
    desde: String, hasta: String, campos: Map<String, Any>, stockNuevo: Int?,
    incremento: Int?, saldoEsperado: Int?, alTerminar: (CambioProducto?) -> Unit
) {
    runTransaction(object : Transaction.Handler {
        private var resultado: CambioProducto? = null

        override fun doTransaction(catalogo: MutableData): Transaction.Result {
            resultado = null
            val origen = catalogo.child(desde)
            val destino = catalogo.child(hasta)
            val migrado = origen.value ?: return Transaction.success(catalogo)
            if (destino.value != null) return Transaction.success(catalogo)
            val previo = origen.child("stock_actual").getValue(Int::class.java)
                ?: origen.child("currentStock").getValue(Int::class.java) ?: 0
            if (saldoEsperado != null && saldoEsperado != previo) return Transaction.success(catalogo)
            val cantidad = incremento?.let { previo.toLong() + it } ?: (stockNuevo ?: previo).toLong()
            if (cantidad !in 0L..Int.MAX_VALUE.toLong()) return Transaction.abort()
            val siguiente = cantidad.toInt()

            resultado = CambioProducto(previo, siguiente, campos.keys.associateWith { origen.child(it).value }
                .toMutableMap().apply {
                    put("codigo_barras", desde)
                    if (get("precio_unitario") == null) put("precio_unitario", origen.child("unitPrice").value)
                })
            destino.value = migrado
            campos.forEach { (key, value) -> destino.child(key).value = value }
            destino.child("stock_actual").value = siguiente
            origen.value = null
            return Transaction.success(catalogo)
        }

        override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
            alTerminar(resultado.takeIf { error == null && committed })
        }
    }, false)
}

internal data class SalidaInventario(
    val codigo: String,
    val nombre: String,
    val anterior: Long,
    val actual: Long,
    val importe: Double? = null,
    val precioUnitario: Double? = null
)

internal fun auditoriaSalidas(
    salidas: List<SalidaInventario>, context: Context, referencia: String, origen: String,
    responsable: String = PresenciaManager.obtenerNombreUsuario(context)
): Map<String, Any> {
    val ahora = java.util.Date()
    val fecha = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm:ss", java.util.Locale.getDefault()).format(ahora)
    val usuario = responsable.ifBlank { "Administrador" }
    return salidas.associate { salida ->
        val id = java.util.UUID.randomUUID().toString()
        "auditoria_productos/$id" to mapOf(
            "id" to id,
            "tipo_operacion" to "VENTA_DESCUENTO",
            "codigo_barras" to salida.codigo,
            "nombre_producto" to salida.nombre,
            "stock_anterior" to salida.anterior,
            "stock_nuevo" to salida.actual,
            "usuario_nombre" to usuario,
            "usuario_id" to PresenciaManager.obtenerOcrearUserId(context),
            "cantidad" to salida.anterior - salida.actual,
            "usuario_rol" to "Administrador",
            "dispositivo_modelo" to DeviceInfoProvider.getDeviceModel(),
            "fecha_hora" to fecha,
            "timestamp" to ahora.time,
            "referencia" to referencia,
            "detalles" to origen
        ) + buildMap<String, Any> {
            salida.importe?.takeIf { it.isFinite() }?.let { put("importe", it) }
            salida.precioUnitario?.takeIf { it.isFinite() }?.let { put("precio_unitario", it) }
            if (salida.anterior == 5L && salida.actual == 4L) put("alerta_umbral", "STOCK_5_A_4")
        }
    }
}

internal fun DatabaseReference.descontarPedidos(pedidos: List<Pedido>, alTerminar: (List<SalidaInventario>?) -> Unit) {
    val lineasPorProducto = pedidos.filter { it.barcode.isNotBlank() }.groupBy { it.barcode }
    val cantidades = lineasPorProducto.mapValues { (_, lineas) -> lineas.sumOf { it.cantidad.toLong() } }
    if (cantidades.isEmpty()) {
        alTerminar(emptyList())
        return
    }
    val movimiento = java.util.UUID.randomUUID().toString()
    child("productos_catalogo").runTransaction(object : Transaction.Handler {
        override fun doTransaction(catalogo: MutableData): Transaction.Result {
            val saldos = cantidades.mapValues { (codigo, _) ->
                val producto = catalogo.child(codigo)
                producto.child("stock_actual").getValue(Long::class.java)
                    ?: producto.child("currentStock").getValue(Long::class.java) ?: 0L
            }
            if (cantidades.any { (codigo, cantidad) -> cantidad <= 0 || saldos.getValue(codigo) < cantidad }) {
                return Transaction.success(catalogo)
            }
            for ((codigo, cantidad) in cantidades) {
                val producto = catalogo.child(codigo)
                producto.child("stock_actual").value = saldos.getValue(codigo) - cantidad
                producto.child("ultimo_descuento").value = movimiento
            }
            return Transaction.success(catalogo)
        }

        override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
            val confirmado = error == null && committed && snapshot != null && cantidades.keys.all {
                snapshot.child(it).child("ultimo_descuento").getValue(String::class.java) == movimiento
            }
            if (!confirmado) {
                alTerminar(null)
                return
            }
            val salidas = cantidades.map { (codigo, cantidad) ->
                val producto = snapshot.child(codigo)
                val actual = requireNotNull(producto.child("stock_actual").getValue(Long::class.java))
                val lineas = lineasPorProducto.getValue(codigo)
                val nombre = producto.child("nombre").getValue(String::class.java) ?: lineas.first().nombre
                val precioUnitario = lineas.map { it.precioUnidad }.distinct().singleOrNull()
                SalidaInventario(codigo, nombre, actual + cantidad, actual, lineas.sumOf { it.subtotal() }, precioUnitario)
            }
            alTerminar(salidas)
        }
    }, false)
}

internal fun DatabaseReference.devolverPedidos(
    pedidos: List<Pedido>,
    movimiento: String = "DEV_${java.util.UUID.randomUUID()}"
): com.google.android.gms.tasks.Task<Void> {
    val cantidades = pedidos.filter { it.barcode.isNotBlank() }
        .groupBy { it.barcode }.mapValues { (_, lineas) -> lineas.sumOf { it.cantidad.toLong() } }
    if (cantidades.isEmpty()) return com.google.android.gms.tasks.Tasks.forResult(null)

    val tarea = com.google.android.gms.tasks.TaskCompletionSource<Void>()
    child("productos_catalogo").runTransaction(object : Transaction.Handler {
        override fun doTransaction(catalogo: MutableData): Transaction.Result {
            val ajustes = mutableMapOf<String, Long>()
            for ((codigo, cantidad) in cantidades) {
                val producto = catalogo.child(codigo)
                if (producto.child("devoluciones").child(movimiento).value == true) continue
                val actual = producto.child("stock_actual").getValue(Long::class.java)
                    ?: producto.child("currentStock").getValue(Long::class.java) ?: return Transaction.success(catalogo)
                if (cantidad <= 0 || actual !in 0L..Int.MAX_VALUE.toLong() ||
                    actual + cantidad > Int.MAX_VALUE) return Transaction.success(catalogo)
                ajustes[codigo] = actual + cantidad
            }
            ajustes.forEach { (codigo, saldo) ->
                val producto = catalogo.child(codigo)
                producto.child("stock_actual").value = saldo
                producto.child("devoluciones").child(movimiento).value = true
            }
            return Transaction.success(catalogo)
        }

        override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
            val devuelto = error == null && committed && cantidades.keys.all {
                snapshot?.child(it)?.child("devoluciones")?.child(movimiento)?.value == true
            }
            if (devuelto) tarea.setResult(null)
            else tarea.setException(error?.toException() ?: IllegalStateException("No se pudo devolver stock a un producto existente."))
        }
    }, false)
    return tarea.task
}

internal fun DatabaseReference.anularConsumo(
    sala: Sala, pedido: Pedido, usuario: String, alTerminar: (Boolean) -> Unit
) {
    val id = pedido.idFirebase.takeIf { it.isNotBlank() } ?: run { alTerminar(false); return }
    val salaRef = child("salas").child(sala.id.toString())
    val movimiento = java.util.UUID.randomUUID().toString()
    val bitacora = child("auditoria_registros").child(id)
    bitacora.get().addOnSuccessListener { registro ->
        salaRef.runTransaction(object : Transaction.Handler {
            override fun doTransaction(datos: MutableData): Transaction.Result {
                val pedidos = datos.child("pedidos")
                val lista = pedidos.children.mapNotNull { it.getValue(Pedido::class.java) }
                if (lista.none { it.idFirebase == id }) return Transaction.success(datos)
                pedidos.value = lista.filterNot { it.idFirebase == id }
                datos.child("anulacion_pendiente").child(id).value = movimiento
                return Transaction.success(datos)
            }

            override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
                val confirmado = error == null && committed &&
                    snapshot?.child("anulacion_pendiente")?.child(id)?.getValue(String::class.java)?.isNotBlank() == true
                if (!confirmado) {
                    alTerminar(false)
                    return
                }

                val cambios = mutableMapOf<String, Any?>(
                    "registros/$id" to null,
                    "salas/${sala.id}/anulacion_pendiente/$id" to null
                )
                if (registro.exists()) {
                    cambios["auditoria_registros/$id/eliminado"] = true
                    cambios["auditoria_registros/$id/eliminadoPor"] = usuario
                    cambios["auditoria_registros/$id/motivoEliminacion"] = "Consumo retirado de ${sala.nombre}"
                    cambios["auditoria_registros/$id/fechaEliminacion"] =
                        java.text.SimpleDateFormat("dd/MM/yyyy HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
                }
                val pedidosDevueltos = if (pedido.stockDescontado) listOf(pedido) else emptyList()
                devolverPedidos(pedidosDevueltos, "ANUL_$id").addOnCompleteListener { devolucion ->
                    if (devolucion.isSuccessful) {
                        updateChildren(cambios).addOnCompleteListener { alTerminar(it.isSuccessful) }
                    } else alTerminar(false)
                }
            }
        }, false)
    }.addOnFailureListener { alTerminar(false) }
}
