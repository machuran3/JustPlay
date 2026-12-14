package com.example.adminjustplay

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.*
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.ValueEventListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Modelo inmutable para auditoría de operaciones sobre el catálogo de productos.
 */
data class ProductAuditEvent(
    val id: String = "",
    val tipoOperacion: String = "", // "CREACION", "EDICION", "ELIMINACION", "AJUSTE_STOCK"
    val codigoBarras: String = "",
    val nombreProducto: String = "",
    val categoria: String = "",
    val precioAnterior: Double = 0.0,
    val precioNuevo: Double = 0.0,
    val stockAnterior: Int = 0,
    val stockNuevo: Int = 0,
    val usuarioNombre: String = "",
    val usuarioRol: String = "",
    val dispositivoModelo: String = "",
    val fechaHora: String = "",
    val timestamp: Long = 0L,
    val detalles: String = ""
)

/**
 * Single Responsibility Principle (SRP):
 * Administra el registro y consulta de la bitácora de auditoría de productos.
 */
class ProductAuditManager(
    private val context: Context,
    private val database: DatabaseReference
) {

    fun registrarAuditoriaProducto(
        tipoOperacion: String,
        codigoBarras: String,
        nombreProducto: String,
        categoria: String = "General",
        precioAnterior: Double = 0.0,
        precioNuevo: Double = 0.0,
        stockAnterior: Int = 0,
        stockNuevo: Int = 0,
        usuarioNombre: String = "Admin",
        usuarioRol: String = "Administrador",
        detalles: String = "",
        cambios: Map<String, Map<String, String>> = emptyMap(),
        alPublicar: (Boolean) -> Unit = {}
    ) {
        val now = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault()).format(Date())
        val timestamp = System.currentTimeMillis()
        val dispositivoModelo = DeviceInfoProvider.getDeviceModel()

        val logId = database.child("auditoria_productos").push().key ?: run { alPublicar(false); return }
        val logData = mapOf(
            "id" to logId,
            "tipo_operacion" to tipoOperacion,
            "codigo_barras" to codigoBarras,
            "nombre_producto" to nombreProducto,
            "categoria" to categoria,
            "precio_anterior" to precioAnterior,
            "precio_nuevo" to precioNuevo,
            "stock_anterior" to stockAnterior,
            "stock_nuevo" to stockNuevo,
            "usuario_nombre" to usuarioNombre,
            "usuario_id" to PresenciaManager.obtenerOcrearUserId(context),
            "cambios" to cambios,
            "usuario_rol" to usuarioRol,
            "dispositivo_modelo" to dispositivoModelo,
            "fecha_hora" to now,
            "timestamp" to timestamp,
            "detalles" to detalles
        )

        database.child("auditoria_productos").child(logId).setValue(logData)
            .addOnCompleteListener { alPublicar(it.isSuccessful) }
    }

    fun mostrarDialogoHistorialAuditoriaProductos() {
        val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_historial_auditoria, null)
        val tvTitulo = dialogView.findViewById<TextView>(R.id.tvDialogAuditTitulo)
        val tvContador = dialogView.findViewById<TextView>(R.id.tvDialogAuditContador)
        val tvSub = dialogView.findViewById<TextView>(R.id.tvDialogAuditSubtitulo)
        val btnCerrar = dialogView.findViewById<TextView>(R.id.btnDialogAuditCerrar)
        val etBuscar = dialogView.findViewById<EditText>(R.id.etDialogAuditBuscar)
        val llContenedor = dialogView.findViewById<LinearLayout>(R.id.llDialogAuditContenedor)
        val tvEstado = dialogView.findViewById<TextView>(R.id.tvDialogAuditEstado)

        // Ocultar checkboxes de salas/cines/autitos/dance (este diálogo es SOLO de productos)
        dialogView.findViewById<View>(R.id.cbAuditCine)?.visibility = View.GONE
        dialogView.findViewById<View>(R.id.cbAuditAutitos)?.visibility = View.GONE
        dialogView.findViewById<View>(R.id.cbAuditDance)?.visibility = View.GONE

        val btnFiltroFecha = dialogView.findViewById<android.widget.Button>(R.id.btnAuditFiltroFecha)
        val btnLimpiarFecha = dialogView.findViewById<android.widget.Button>(R.id.btnAuditLimpiarFecha)
        val btnHoraInicio = dialogView.findViewById<android.widget.Button>(R.id.btnAuditHoraInicio)
        val btnHoraFin = dialogView.findViewById<android.widget.Button>(R.id.btnAuditHoraFin)
        val btnLimpiarHoras = dialogView.findViewById<android.widget.Button>(R.id.btnAuditLimpiarHoras)

        var fechaFiltro: String? = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date())
        var horaInicio: String? = null
        var horaFin: String? = null
        btnFiltroFecha?.text = "📅 Hoy ($fechaFiltro)"

        tvTitulo.text = "📦 Auditoría de Catálogo & Precios"
        tvSub.text = "Registro forense de quién (Empleado / Admin) creó, modificó precios, ajustó stock o eliminó productos."

        val dialog = AlertDialog.Builder(context)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        btnCerrar.setOnClickListener { dialog.dismiss() }

        val todosLosItems = mutableListOf<ProductAuditEvent>()

        fun renderizarEventos(lista: List<ProductAuditEvent>) {
            llContenedor.removeAllViews()
            tvContador.text = "${lista.size} eventos"

            if (lista.isEmpty()) {
                val tvVacio = TextView(context).apply {
                    text = "No se encontraron registros de cambios de productos."
                    setTextColor(Color.parseColor("#888888"))
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(0, 24, 0, 24)
                }
                llContenedor.addView(tvVacio)
                return
            }

            for (ev in lista) {
                val itemView = LayoutInflater.from(context).inflate(R.layout.item_auditoria, llContenedor, false)

                val tvFecha = itemView.findViewById<TextView>(R.id.tvAuditFechaHora)
                val tvBadge = itemView.findViewById<TextView>(R.id.tvAuditBadgeAccion)
                val tvTituloItem = itemView.findViewById<TextView>(R.id.tvAuditTitulo)
                val tvResp = itemView.findViewById<TextView>(R.id.tvAuditResponsable)
                val tvDisp = itemView.findViewById<TextView>(R.id.tvAuditDispositivo)
                val tvDet = itemView.findViewById<TextView>(R.id.tvAuditDetalles)
                val tvHighlight = itemView.findViewById<TextView>(R.id.tvAuditHighlight)

                tvFecha.text = ev.fechaHora

                val (badgeColor, badgeIcon, badgeText) = when (ev.tipoOperacion.uppercase()) {
                    "CREACION" -> Triple("#00E676", "✨", "CREACIÓN")
                    "ELIMINACION" -> Triple("#FF5252", "🗑️", "ELIMINACIÓN")
                    "EDICION", "MODIFICACION" -> Triple("#FFB300", "✏️", "EDICIÓN")
                    "VENTA_DESCUENTO", "AJUSTE_STOCK" -> Triple("#00E5FF", "📦", "STOCK")
                    else -> Triple("#DEFF9A", "🏷️", ev.tipoOperacion)
                }
                tvBadge.text = "$badgeIcon $badgeText"
                tvBadge.setTextColor(Color.parseColor(badgeColor))

                val catTag = if (ev.categoria.isNotBlank() && ev.categoria != "General") " (${ev.categoria})" else ""
                tvTituloItem.text = "🍿 ${ev.nombreProducto}$catTag"

                tvResp.text = "👤 Precio fijado por: ${ev.usuarioNombre} (${ev.usuarioRol})"
                val dispStr = if (ev.dispositivoModelo.isNotBlank()) ev.dispositivoModelo else "Terminal POS / Móvil"
                tvDisp.text = "📱 Dispositivo: $dispStr"

                val barCodeStr = if (ev.codigoBarras.isNotBlank()) "Cód: ${ev.codigoBarras}" else ""
                val detStr = if (ev.detalles.isNotBlank()) " | ${ev.detalles}" else ""
                tvDet.text = "$barCodeStr$detStr".trimStart(' ', '|')

                // Comparación de cambios de precio y stock estilo registros
                val esCambioPrecio = ev.tipoOperacion.uppercase() in listOf("EDICION", "MODIFICACION", "MIGRACION_CODIGO") && ev.precioAnterior != ev.precioNuevo && ev.precioNuevo > 0.0
                val textoHighlight = if (esCambioPrecio) {
                    "💲 PRECIO ASIGNADO: ${ev.precioAnterior} Bs ➔ ${ev.precioNuevo} Bs  |  📦 Stock: ${ev.stockAnterior} ➔ ${ev.stockNuevo}"
                } else if (ev.tipoOperacion.uppercase() == "CREACION") {
                    "💲 PRECIO INICIAL: ${ev.precioNuevo} Bs  |  📦 Stock Inicial: ${ev.stockNuevo}"
                } else if (ev.tipoOperacion.uppercase() == "ELIMINACION") {
                    "🗑️ Eliminado del catálogo (Precio que tenía: ${ev.precioAnterior} Bs)"
                } else {
                    "💰 Precio: ${ev.precioNuevo} Bs  |  📦 Stock: ${ev.stockNuevo}"
                }
                tvHighlight.text = textoHighlight
                tvHighlight.setTextColor(Color.parseColor(if (ev.tipoOperacion.uppercase() == "ELIMINACION") "#FF5252" else if (esCambioPrecio) "#FFD54F" else "#00E676"))

                llContenedor.addView(itemView)
            }
        }

        fun extraerFechaNorm(fh: String): String {
            val parte = fh.trim().substringBefore(" ").replace("-", "/")
            val p = parte.split("/")
            return if (p.size == 3 && p[0].length == 4) {
                "${p[2].padStart(2, '0')}/${p[1].padStart(2, '0')}/${p[0]}"
            } else if (p.size == 3) {
                "${p[0].padStart(2, '0')}/${p[1].padStart(2, '0')}/${p[2]}"
            } else parte
        }

        fun extraerHoraNorm(fh: String): String? {
            val m = Regex("""(\d{1,2}):(\d{2})""").find(fh) ?: return null
            return "${m.groupValues[1].padStart(2, '0')}:${m.groupValues[2]}"
        }

        fun aplicarFiltrosYRenderizar() {
            val q = etBuscar.text?.toString()?.trim()?.lowercase() ?: ""
            val filtrados = todosLosItems.filter { ev ->
                val okFecha = fechaFiltro.isNullOrEmpty() || extraerFechaNorm(ev.fechaHora) == fechaFiltro
                val okHora = if (horaInicio == null && horaFin == null) {
                    true
                } else {
                    val h = extraerHoraNorm(ev.fechaHora)
                    h != null && (horaInicio == null || h >= horaInicio!!) && (horaFin == null || h <= horaFin!!)
                }
                val okQuery = q.isEmpty() ||
                    ev.nombreProducto.lowercase().contains(q) ||
                    ev.codigoBarras.lowercase().contains(q) ||
                    ev.usuarioNombre.lowercase().contains(q) ||
                    ev.tipoOperacion.lowercase().contains(q) ||
                    ev.categoria.lowercase().contains(q) ||
                    ev.fechaHora.lowercase().contains(q) ||
                    ev.detalles.lowercase().contains(q)
                okFecha && okHora && okQuery
            }
            renderizarEventos(filtrados)
        }

        btnFiltroFecha?.setOnClickListener {
            val cal = java.util.Calendar.getInstance()
            android.app.DatePickerDialog(context, { _, year, month, day ->
                fechaFiltro = String.format("%02d/%02d/%d", day, month + 1, year)
                btnFiltroFecha.text = "📅 $fechaFiltro"
                aplicarFiltrosYRenderizar()
            }, cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH), cal.get(java.util.Calendar.DAY_OF_MONTH)).show()
        }
        btnLimpiarFecha?.setOnClickListener {
            fechaFiltro = null
            btnFiltroFecha?.text = "📅 Fecha: Todas"
            aplicarFiltrosYRenderizar()
        }
        btnHoraInicio?.setOnClickListener {
            val cal = java.util.Calendar.getInstance()
            android.app.TimePickerDialog(context, { _, hourOfDay, minute ->
                horaInicio = String.format("%02d:%02d", hourOfDay, minute)
                btnHoraInicio.text = "⏰ Desde: $horaInicio"
                aplicarFiltrosYRenderizar()
            }, cal.get(java.util.Calendar.HOUR_OF_DAY), 0, true).show()
        }
        btnHoraFin?.setOnClickListener {
            val cal = java.util.Calendar.getInstance()
            android.app.TimePickerDialog(context, { _, hourOfDay, minute ->
                horaFin = String.format("%02d:%02d", hourOfDay, minute)
                btnHoraFin.text = "⏰ Hasta: $horaFin"
                aplicarFiltrosYRenderizar()
            }, cal.get(java.util.Calendar.HOUR_OF_DAY), 59, true).show()
        }
        btnLimpiarHoras?.setOnClickListener {
            horaInicio = null
            horaFin = null
            btnHoraInicio?.text = "⏰ Desde: Inicio"
            btnHoraFin?.text = "⏰ Hasta: Fin"
            aplicarFiltrosYRenderizar()
        }

        etBuscar.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                aplicarFiltrosYRenderizar()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                todosLosItems.clear()
                if (!snapshot.exists() || !snapshot.hasChildren()) {
                    tvEstado.text = "No hay registros de cambios de productos."
                    tvContador.text = "0 eventos"
                    return
                }

                for (snap in snapshot.children) {
                    val ev = ProductAuditEvent(
                        id = snap.child("id").getValue(String::class.java) ?: snap.key ?: "",
                        tipoOperacion = snap.child("tipo_operacion").getValue(String::class.java) ?: "",
                        codigoBarras = snap.child("codigo_barras").getValue(String::class.java) ?: "",
                        nombreProducto = snap.child("nombre_producto").getValue(String::class.java) ?: "",
                        categoria = snap.child("categoria").getValue(String::class.java) ?: "General",
                        precioAnterior = snap.child("precio_anterior").getValue(Double::class.java) ?: 0.0,
                        precioNuevo = snap.child("precio_nuevo").getValue(Double::class.java) ?: 0.0,
                        stockAnterior = snap.child("stock_anterior").getValue(Int::class.java) ?: 0,
                        stockNuevo = snap.child("stock_nuevo").getValue(Int::class.java) ?: 0,
                        usuarioNombre = snap.child("usuario_nombre").getValue(String::class.java) ?: "Desconocido",
                        usuarioRol = snap.child("usuario_rol").getValue(String::class.java) ?: "Empleado",
                        dispositivoModelo = snap.child("dispositivo_modelo").getValue(String::class.java) ?: "",
                        fechaHora = snap.child("fecha_hora").getValue(String::class.java) ?: "",
                        timestamp = snap.child("timestamp").getValue(Long::class.java) ?: 0L,
                        detalles = snap.child("detalles").getValue(String::class.java) ?: ""
                    )
                    todosLosItems.add(ev)
                }

                todosLosItems.sortByDescending { it.timestamp }
                aplicarFiltrosYRenderizar()
            }

            override fun onCancelled(error: DatabaseError) {
                tvEstado.text = "Error al cargar historial: ${error.message}"
            }
        }

        database.child("auditoria_productos").limitToLast(100).addValueEventListener(listener)
        dialog.setOnDismissListener {
            database.child("auditoria_productos").removeEventListener(listener)
        }

        dialog.show()
    }
}
