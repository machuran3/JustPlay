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

internal fun DatabaseReference.guardarProductoConStock(
    campos: Map<String, Any>,
    stockNuevo: Int?,
    incremento: Int?,
    alTerminar: (anterior: Int?, actual: Int?) -> Unit
) {
    runTransaction(object : Transaction.Handler {
        private var previo = 0
        private var siguiente = 0

        override fun doTransaction(producto: MutableData): Transaction.Result {
            val stock = producto.child("stock_actual")
            previo = stock.getValue(Int::class.java) ?: producto.child("currentStock").getValue(Int::class.java) ?: 0
            val cantidad = incremento?.let { previo.toLong() + it } ?: (stockNuevo ?: previo).toLong()
            if (cantidad !in 0L..Int.MAX_VALUE.toLong()) return Transaction.abort()
            siguiente = cantidad.toInt()
            for ((campo, valor) in campos) producto.child(campo).value = valor
            if (stockNuevo != null || incremento != null) stock.value = siguiente
            return Transaction.success(producto)
        }

        override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
            if (error == null && committed) alTerminar(previo, siguiente)
            else alTerminar(null, null)
        }
    }, false)
}

internal data class SalidaInventario(
    val codigo: String, val nombre: String, val anterior: Long, val actual: Long
)

internal fun auditoriaSalidas(
    salidas: List<SalidaInventario>, context: Context, referencia: String, origen: String
): Map<String, Any> {
    val ahora = java.util.Date()
    val fecha = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm:ss", java.util.Locale.getDefault()).format(ahora)
    val usuario = PresenciaManager.obtenerNombreUsuario(context).ifBlank { "Administrador" }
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
            "usuario_rol" to "Administrador",
            "dispositivo_modelo" to DeviceInfoProvider.getDeviceModel(),
            "fecha_hora" to fecha,
            "timestamp" to ahora.time,
            "referencia" to referencia,
            "detalles" to origen
        )
    }
}

internal fun DatabaseReference.descontarPedidos(pedidos: List<Pedido>, alTerminar: (List<SalidaInventario>?) -> Unit) {
    val cantidades = pedidos.filter { it.barcode.isNotBlank() }
        .groupBy { it.barcode }.mapValues { (_, lineas) -> lineas.sumOf { it.cantidad.toLong() } }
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
                val nombre = producto.child("nombre").getValue(String::class.java)
                    ?: pedidos.first { it.barcode == codigo }.nombre
                SalidaInventario(codigo, nombre, actual + cantidad, actual)
            }
            alTerminar(salidas)
        }
    }, false)
}

internal fun DatabaseReference.devolverPedidos(pedidos: List<Pedido>): com.google.android.gms.tasks.Task<Void> {
    val devoluciones = pedidos.filter { it.barcode.isNotBlank() }
        .groupBy { it.barcode }
        .map { (codigo, lineas) ->
            "$codigo/stock_actual" to com.google.firebase.database.ServerValue.increment(lineas.sumOf { it.cantidad.toLong() })
        }.toMap()
    return child("productos_catalogo").updateChildren(devoluciones)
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
                    snapshot?.child("anulacion_pendiente")?.child(id)?.getValue(String::class.java) == movimiento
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
                if (pedido.stockDescontado && pedido.barcode.isNotBlank()) {
                    cambios["productos_catalogo/${pedido.barcode}/stock_actual"] =
                        com.google.firebase.database.ServerValue.increment(pedido.cantidad.toLong())
                }
                updateChildren(cambios).addOnCompleteListener { alTerminar(it.isSuccessful) }
            }
        }, false)
    }.addOnFailureListener { alTerminar(false) }
}
