package com.example.adminjustplay

import com.google.firebase.database.DataSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal fun formatoAuditoria(patron: String) = SimpleDateFormat(patron, Locale.getDefault()).apply {
    timeZone = TimeZone.getTimeZone("America/La_Paz")
}

internal val camposCodigoProducto = setOf("codigo_barras", "codigo_empresa")
internal val tiposAuditoriaProductos = linkedMapOf(
    "TODAS" to "Todos los movimientos",
    "VENTAS" to "Ventas",
    "ENTRADAS" to "Entradas",
    "ALTAS" to "Altas",
    "EDICIONES" to "Ediciones",
    "CODIGOS" to "Códigos",
    "AJUSTES" to "Ajustes y devoluciones",
    "ANULACIONES" to "Bajas y anulaciones"
)
private val camposAuditables = linkedMapOf(
    "codigo_barras" to "Código de barras",
    "codigo_empresa" to "Código de empresa",
    "nombre" to "Nombre",
    "gramaje" to "Presentación",
    "categoria" to "Categoría",
    "precio_unitario" to "Precio de venta (Bs)",
    "costo_compra" to "Costo de compra (Bs)",
    "stock_minimo_alerta" to "Alerta de stock mínimo",
    "unidad_medida" to "Unidad",
    "activo" to "Activo"
)

internal fun cambiosProducto(anterior: Map<String, Any?>, actual: Map<String, Any?>): Map<String, Map<String, String>> {
    fun texto(valor: Any?) = when (valor) {
        is Number -> valor.toDouble().toString().removeSuffix(".0")
        is Boolean -> if (valor) "Sí" else "No"
        else -> valor?.toString().orEmpty()
    }
    return buildMap {
        for (campo in camposAuditables.keys) {
            if (campo !in actual) continue
            val previo = texto(anterior[campo])
            val nuevo = texto(actual[campo])
            if (previo != nuevo) put(campo, mapOf("anterior" to previo, "nuevo" to nuevo))
        }
    }
}

internal val AuditoriaEvento.variacionStock: Long?
    get() = stockAnterior?.let { anterior -> stockActual?.minus(anterior) }

internal val AuditoriaEvento.esEntrada: Boolean get() = accion == "ENTRADA" || accion == "RESTOCK"
internal val AuditoriaEvento.esSalidaVenta: Boolean
    get() = accion == "VENTA_DESCUENTO" || accion == "DESCUENTO_STOCK" || accion == "VENTA"
internal val AuditoriaEvento.esCambioCodigo: Boolean
    get() = accion == "MIGRACION_CODIGO" || camposModificados.any { it in camposCodigoProducto }
internal val AuditoriaEvento.esEdicionProducto: Boolean
    get() = accion in setOf("EDICION", "MODIFICACION") || camposModificados.any { it !in camposCodigoProducto }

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
            evento.codigosRelacionados.none { it.contains(producto, ignoreCase = true) } &&
            !evento.elemento.contains(producto, ignoreCase = true)) return false
        if (responsable.isNotBlank() &&
            !evento.usuarioNombre.contains(responsable, ignoreCase = true) &&
            !evento.usuarioId.equals(responsable, ignoreCase = true) &&
            !evento.dispositivo.contains(responsable, ignoreCase = true) &&
            !evento.terminalId.contains(responsable, ignoreCase = true)) return false
        if (desde != null && evento.timestamp < desde) return false
        if (hastaExclusivo != null && evento.timestamp >= hastaExclusivo) return false
        if ((desde != null || hastaExclusivo != null) && evento.timestamp <= 0L) return false
        return when (tipo) {
            "ENTRADAS" -> evento.esEntrada
            "ALTAS" -> evento.accion == "CREACION"
            "VENTAS" -> evento.esSalidaVenta || evento.accion == "REGISTRO_VENTA" && evento.tipo == TipoAuditoriaEvento.VENTA
            "EDICIONES" -> evento.esEdicionProducto
            "CODIGOS" -> evento.esCambioCodigo
            "AJUSTES" -> evento.accion in setOf("AJUSTE_STOCK", "DEVOLUCION_STOCK") ||
                evento.accion == "MIGRACION_CODIGO" && evento.stockAnterior != evento.stockActual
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
    val cambios = snap.child("cambios")
    val campos = camposAuditables.keys.filter { cambios.hasChild(it) }.toSet()
    val detalleOriginal = texto("detalles")
    val codigos = camposCodigoProducto.flatMap { campo ->
        cambios.child(campo).children.mapNotNull { it.getValue(String::class.java) }
    } + if (accion == "MIGRACION_CODIGO" && !cambios.exists()) {
        Regex("Código (?:migrado de )?(\\S+) (?:a|→) (\\S+)").find(detalleOriginal)?.groupValues?.drop(1).orEmpty()
    } else emptyList()
    val categoria = texto("categoria").takeUnless { it == "General" }.orEmpty()
    val precioAnterior = numero("precio_anterior")
    val precioNuevo = numero("precio_nuevo")
    val cambiaPrecio = accion in setOf("EDICION", "MODIFICACION", "MIGRACION_CODIGO") &&
        precioAnterior != precioNuevo && precioNuevo != null && precioNuevo > 0.0
    val (tipo, titulo) = when (accion) {
        "ENTRADA", "RESTOCK" -> TipoAuditoriaEvento.PRODUCTO to "Entrada de mercancía"
        "VENTA", "VENTA_DESCUENTO", "DESCUENTO_STOCK" -> TipoAuditoriaEvento.VENTA to "Venta de producto"
        "CREACION" -> TipoAuditoriaEvento.PRODUCTO to "Producto creado"
        "MIGRACION_CODIGO" -> TipoAuditoriaEvento.MODIFICACION to
            if (campos == setOf("codigo_empresa")) "Código de empresa cambiado" else "Cambio de código"
        "EDICION", "MODIFICACION" -> TipoAuditoriaEvento.MODIFICACION to "Producto editado"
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
        detalleOriginal.takeIf { it.isNotBlank() },
        if (cambiaPrecio && "precio_unitario" !in campos) "Precio $precioAnterior → $precioNuevo Bs" else null,
        numero("costo_unitario")?.let { "Costo unitario $it Bs" },
        numero("precio_unitario")?.let { "Precio unitario $it Bs" },
        numero("importe")?.let { "Total del producto $it Bs" },
        texto("fecha_venta").takeIf { it.isNotBlank() && it != fecha }?.let { "Hora de venta $it" },
        categoria.takeIf { it.isNotBlank() },
        codigo.takeIf { it.isNotBlank() }?.let { "Código $it" }
    ).joinToString(" · ")
    val detalleCampos = campos.map { campo ->
        fun valor(lado: String) = cambios.child(campo).child(lado).getValue(String::class.java).orEmpty()
            .ifBlank { "Sin valor" }
        "${camposAuditables.getValue(campo)}  ${valor("anterior")} → ${valor("nuevo")}"
    }
    return AuditoriaEvento(
        id = id,
        tipo = tipo,
        categoria = categoria,
        tituloBadge = titulo,
        usuarioNombre = texto("usuario_nombre").takeUnless { it == "Sin operador registrado" }.orEmpty(),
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
        detalles = (listOf(detalles) + detalleCampos).filter { it.isNotBlank() }.joinToString("\n"),
        codigoProducto = codigo,
        usuarioId = texto("usuario_id"),
        terminalId = texto("terminal_id"),
        esProducto = true,
        codigosRelacionados = codigos.filter { it.isNotBlank() },
        camposModificados = campos
    )
}
