package com.example.adminjustplay

import com.google.firebase.database.DataSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal fun formatoAuditoria(patron: String) = SimpleDateFormat(patron, Locale.getDefault()).apply {
    timeZone = TimeZone.getTimeZone("America/La_Paz")
}

internal val AuditoriaEvento.esEntrada: Boolean get() = accion == "ENTRADA" || accion == "RESTOCK"
internal val AuditoriaEvento.esSalidaVenta: Boolean
    get() = accion == "VENTA_DESCUENTO" || accion == "DESCUENTO_STOCK" || accion == "VENTA"
internal val AuditoriaEvento.esAlertaStock: Boolean
    get() = esSalidaVenta && stockAnterior == 5L && stockActual == 4L

internal data class FiltrosMovimientos(
    val producto: String = "",
    val responsable: String = "",
    val tipo: String = "TODAS",
    val desde: Long? = null,
    val hastaExclusivo: Long? = null
) {
    fun incluye(evento: AuditoriaEvento): Boolean {
        if (producto.isNotBlank() &&
            !evento.codigoProducto.contains(producto, ignoreCase = true) &&
            !evento.elemento.contains(producto, ignoreCase = true)) return false
        if (responsable.isNotBlank() &&
            !evento.usuarioNombre.contains(responsable, ignoreCase = true) &&
            !evento.usuarioId.equals(responsable, ignoreCase = true)) return false
        if (desde != null && evento.timestamp < desde) return false
        if (hastaExclusivo != null && evento.timestamp >= hastaExclusivo) return false
        if ((desde != null || hastaExclusivo != null) && evento.timestamp <= 0L) return false
        return when (tipo) {
            "ENTRADAS" -> evento.esEntrada
            "VENTAS" -> evento.esSalidaVenta || evento.accion == "REGISTRO_VENTA" && evento.tipo == TipoAuditoriaEvento.VENTA
            "UMBRAL" -> evento.esAlertaStock
            "AJUSTES" -> evento.accion == "AJUSTE_STOCK" || evento.accion == "DEVOLUCION_STOCK"
            "ANULACIONES" -> evento.tipo == TipoAuditoriaEvento.ELIMINACION
            else -> true
        }
    }
}

internal fun leerAuditoriaProducto(snap: DataSnapshot, timestampLegado: (String, String) -> Long): AuditoriaEvento {
    fun texto(campo: String) = snap.child(campo).getValue(String::class.java).orEmpty()
    fun numero(campo: String) = (snap.child(campo).value as? Number)?.toDouble()
    val id = texto("id").ifBlank { snap.key.orEmpty() }
    val accion = texto("tipo_operacion").uppercase(Locale.ROOT)
    val codigo = texto("codigo_barras")
    val categoria = texto("categoria").takeUnless { it == "General" }.orEmpty()
    val precioAnterior = numero("precio_anterior")
    val precioNuevo = numero("precio_nuevo")
    val cambiaPrecio = accion in setOf("EDICION", "MODIFICACION", "MIGRACION_CODIGO") &&
        precioAnterior != precioNuevo && precioNuevo != null && precioNuevo > 0.0
    val (tipo, titulo) = when (accion) {
        "ENTRADA", "RESTOCK" -> TipoAuditoriaEvento.PRODUCTO to "Entrada de mercancía"
        "VENTA", "VENTA_DESCUENTO", "DESCUENTO_STOCK" -> TipoAuditoriaEvento.VENTA to "Venta de producto"
        "CREACION" -> TipoAuditoriaEvento.PRODUCTO to "Producto creado"
        "ELIMINACION" -> TipoAuditoriaEvento.ELIMINACION to "Producto eliminado"
        "DEVOLUCION_STOCK" -> TipoAuditoriaEvento.PRODUCTO to "Devolución al inventario"
        "AJUSTE_STOCK" -> TipoAuditoriaEvento.PRODUCTO to "Ajuste de inventario"
        else -> if (cambiaPrecio) TipoAuditoriaEvento.MODIFICACION to "Precio modificado"
            else TipoAuditoriaEvento.PRODUCTO to "Catálogo actualizado"
    }
    val fecha = texto("fecha_hora")
    val timestamp = (snap.child("timestamp").value as? Number)?.toLong()?.takeIf { it > 0 }
        ?: timestampLegado(id, fecha)
    val detalles = listOfNotNull(
        texto("detalles").takeIf { it.isNotBlank() },
        if (cambiaPrecio) "Precio $precioAnterior → $precioNuevo Bs" else null,
        numero("costo_unitario")?.let { "Costo unitario $it Bs" },
        numero("precio_unitario")?.let { "Precio unitario $it Bs" },
        numero("importe")?.let { "Total del producto $it Bs" },
        texto("fecha_venta").takeIf { it.isNotBlank() && it != fecha }?.let { "Hora de venta $it" },
        categoria.takeIf { it.isNotBlank() },
        codigo.takeIf { it.isNotBlank() }?.let { "Código $it" }
    ).joinToString(" · ")
    val evento = AuditoriaEvento(
        id = id,
        tipo = tipo,
        categoria = categoria,
        tituloBadge = titulo,
        usuarioNombre = texto("usuario_nombre").ifBlank { "Sin autor registrado" },
        usuarioRol = texto("usuario_rol"),
        dispositivo = texto("dispositivo_modelo"),
        fechaHora = fecha.ifBlank {
            if (timestamp > 0) formatoAuditoria("dd/MM/yyyy HH:mm:ss").format(Date(timestamp)) else ""
        },
        timestamp = timestamp,
        elemento = texto("nombre_producto").ifBlank { "Producto" },
        stockAnterior = (snap.child("stock_anterior").value as? Number)?.toLong(),
        stockActual = (snap.child("stock_nuevo").value as? Number)?.toLong(),
        accion = accion,
        referencia = texto("referencia"),
        detalles = detalles,
        codigoProducto = codigo,
        usuarioId = texto("usuario_id")
    )
    return if (evento.esAlertaStock) evento.copy(tituloBadge = "Alerta de stock · Venta 5 → 4") else evento
}
