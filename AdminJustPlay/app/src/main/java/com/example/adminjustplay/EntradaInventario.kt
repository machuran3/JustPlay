package com.example.adminjustplay

import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.MutableData
import com.google.firebase.database.ServerValue
import com.google.firebase.database.Transaction

internal const val ENTRADAS_INVENTARIO = "entradas_inventario"

internal data class EntradaInventario(
    val id: String,
    val codigo: String,
    val cantidad: Int,
    val usuarioId: String,
    val usuario: String,
    val costo: Double?,
    val referencia: String
) {
    init {
        require(id.isNotBlank() && codigo.isNotBlank() && usuarioId.isNotBlank() && usuario.isNotBlank())
        require(cantidad > 0 && (costo == null || (costo.isFinite() && costo >= 0.0)))
    }

    fun movimiento(nombre: String, anterior: Long, actual: Long): Map<String, Any> = buildMap {
        put("id", id)
        put("tipo_operacion", "ENTRADA")
        put("codigo_barras", codigo)
        put("nombre_producto", nombre)
        put("cantidad", cantidad)
        put("stock_anterior", anterior)
        put("stock_nuevo", actual)
        put("usuario_id", usuarioId)
        put("usuario_nombre", usuario)
        put("usuario_rol", "Administrador")
        put("timestamp", ServerValue.TIMESTAMP)
        if (costo != null) put("costo_unitario", costo)
        if (referencia.isNotBlank()) put("referencia", referencia)
    }
}

internal fun saldoTrasEntrada(anterior: Long, cantidad: Int): Long? =
    if (cantidad > 0 && anterior in 0L..(Int.MAX_VALUE.toLong() - cantidad)) anterior + cantidad else null

internal fun DatabaseReference.registrarEntrada(
    entrada: EntradaInventario,
    completar: (DataSnapshot?, DatabaseError?) -> Unit
) {
    child("productos_catalogo").child(entrada.codigo).runTransaction(object : Transaction.Handler {
        override fun doTransaction(producto: MutableData): Transaction.Result {
            val movimiento = producto.child(ENTRADAS_INVENTARIO).child(entrada.id)
            if (movimiento.value != null) return Transaction.success(producto)
            // Un primer intento puede empezar con una copia local vacía.
            val nombre = producto.child("nombre").getValue(String::class.java)
                ?: return Transaction.success(producto)
            val stock = producto.child("stock_actual")
            val anterior = stock.getValue(Long::class.java)
                ?: producto.child("currentStock").getValue(Long::class.java)
                ?: return Transaction.success(producto)
            val actual = saldoTrasEntrada(anterior, entrada.cantidad) ?: return Transaction.success(producto)
            stock.value = actual
            movimiento.value = entrada.movimiento(nombre, anterior, actual)
            return Transaction.success(producto)
        }

        override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
            val movimiento = snapshot?.child(ENTRADAS_INVENTARIO)?.child(entrada.id)
                ?.takeIf { committed && it.exists() }
            completar(movimiento, error)
        }
    }, false)
}

internal fun DatabaseReference.publicarEntrada(movimiento: DataSnapshot, completar: () -> Unit) {
    val id = requireNotNull(movimiento.key)
    child(ENTRADAS_INVENTARIO).child(id).runTransaction(object : Transaction.Handler {
        override fun doTransaction(destino: MutableData): Transaction.Result {
            if (destino.value != null) return Transaction.abort()
            destino.value = movimiento.value
            return Transaction.success(destino)
        }

        override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
            if (error != null) android.util.Log.w("EntradasInventario", "Entrada $id pendiente de archivo", error.toException())
            completar()
        }
    }, false)
}

internal fun DatabaseReference.eliminarProductoArchivado(codigo: String, completar: (DataSnapshot?) -> Unit) {
    val referencia = child("productos_catalogo").child(codigo)
    referencia.get().addOnSuccessListener { producto ->
        if (!producto.exists()) {
            completar(null)
            return@addOnSuccessListener
        }
        val entradas = producto.child(ENTRADAS_INVENTARIO)
        fun eliminar() {
            referencia.runTransaction(object : Transaction.Handler {
                private var coincide = false
                override fun doTransaction(actual: MutableData): Transaction.Result {
                    coincide = actual.value == producto.value
                    if (coincide) actual.value = null
                    return Transaction.success(actual)
                }

                override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
                    completar(producto.takeIf { error == null && committed && coincide })
                }
            }, false)
        }
        if (!entradas.exists()) {
            eliminar()
        } else {
            child(ENTRADAS_INVENTARIO).get().addOnSuccessListener { archivo ->
                val archivadas = entradas.children.all { entrada ->
                    val guardada = archivo.child(requireNotNull(entrada.key))
                    guardada.exists() && entrada.children.all { campo ->
                        campo.key == "timestamp" || guardada.child(requireNotNull(campo.key)).value == campo.value
                    }
                }
                if (archivadas) eliminar()
                else completar(null)
            }.addOnFailureListener { completar(null) }
        }
    }.addOnFailureListener { completar(null) }
}
