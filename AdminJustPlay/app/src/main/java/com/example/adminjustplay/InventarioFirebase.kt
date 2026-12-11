package com.example.adminjustplay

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

internal fun DatabaseReference.descontarPedidos(pedidos: List<Pedido>, alTerminar: (Boolean) -> Unit) {
    val cantidades = pedidos.filter { it.barcode.isNotBlank() }
        .groupBy { it.barcode }.mapValues { (_, lineas) -> lineas.sumOf { it.cantidad.toLong() } }
    if (cantidades.isEmpty()) {
        alTerminar(true)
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
            alTerminar(error == null && committed && cantidades.keys.all {
                snapshot?.child(it)?.child("ultimo_descuento")?.getValue(String::class.java) == movimiento
            })
        }
    }, false)
}

internal fun DatabaseReference.devolverPedidos(pedidos: List<Pedido>) {
    val devoluciones = pedidos.filter { it.barcode.isNotBlank() }
        .groupBy { it.barcode }
        .map { (codigo, lineas) ->
            "$codigo/stock_actual" to com.google.firebase.database.ServerValue.increment(lineas.sumOf { it.cantidad.toLong() })
        }.toMap()
    if (devoluciones.isNotEmpty()) child("productos_catalogo").updateChildren(devoluciones)
}
