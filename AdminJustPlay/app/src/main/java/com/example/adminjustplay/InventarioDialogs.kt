package com.example.adminjustplay

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Context
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Toast
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import org.json.JSONObject
import java.util.Calendar
import java.util.Date
import java.util.TimeZone

private fun camposInventario(context: Context) = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    val margen = (24 * resources.displayMetrics.density).toInt()
    setPadding(margen, 0, margen, 0)
}

private fun LinearLayout.campo(etiqueta: String, tipo: Int = InputType.TYPE_CLASS_TEXT) =
    EditText(context).apply {
        hint = etiqueta
        inputType = tipo
        isSingleLine = true
        this@campo.addView(this)
    }

internal fun mostrarFormularioEntrada(
    context: Context,
    database: DatabaseReference,
    codigo: String,
    producto: String,
    usuarioId: String,
    usuario: String
) {
    val campos = camposInventario(context)
    val unidades = campos.campo("Unidades recibidas", InputType.TYPE_CLASS_NUMBER)
    val costo = campos.campo("Costo unitario en Bs (opcional)", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
    val referencia = campos.campo("Lote o referencia (opcional)")
    val pendientes = context.getSharedPreferences("entradas_pendientes", Context.MODE_PRIVATE)
    val clave = "$usuarioId:$codigo"
    var entrada = pendientes.getString(clave, null)?.let { datos ->
        val guardada = JSONObject(datos)
        EntradaInventario(guardada.getString("id"), codigo, guardada.getInt("cantidad"), usuarioId,
            guardada.getString("responsable"), guardada.optDouble("costo").takeIf { it.isFinite() },
            guardada.optString("referencia"))
    }
    entrada?.let {
        unidades.setText(it.cantidad.toString())
        costo.setText(it.costo?.toString().orEmpty())
        referencia.setText(it.referencia)
        listOf(unidades, costo, referencia).forEach { campo -> campo.isEnabled = false }
    }
    val dialogo = AlertDialog.Builder(context)
        .setTitle("Entrada de $producto")
        .setMessage("Código $codigo · Registra ${entrada?.usuario ?: usuario}")
        .setView(campos)
        .setPositiveButton(if (entrada == null) "Registrar entrada" else "Confirmar entrada pendiente", null)
        .setNegativeButton("Cancelar", null)
        .show()
    val confirmar = dialogo.getButton(AlertDialog.BUTTON_POSITIVE)
    val cancelar = dialogo.getButton(AlertDialog.BUTTON_NEGATIVE)
    confirmar.setOnClickListener {
        val cantidad = unidades.text.toString().toIntOrNull()
        val textoCosto = costo.text.toString().trim()
        val importe = textoCosto.replace(',', '.').toDoubleOrNull()
        if (cantidad == null || cantidad <= 0) {
            unidades.error = "Ingresa una cantidad entera mayor a cero"
            return@setOnClickListener
        }
        if (textoCosto.isNotEmpty() && (importe == null || !importe.isFinite() || importe < 0.0)) {
            costo.error = "Ingresa un costo válido"
            return@setOnClickListener
        }
        val esReintento = entrada != null
        val solicitud = entrada ?: run {
            val id = database.child(ENTRADAS_INVENTARIO).push().key ?: return@setOnClickListener
            val nueva = EntradaInventario(id, codigo, cantidad, usuarioId, usuario, importe, referencia.text.toString().trim())
            val datos = JSONObject().put("id", id).put("cantidad", cantidad).put("responsable", usuario)
                .put("costo", importe).put("referencia", nueva.referencia)
            if (!pendientes.edit().putString(clave, datos.toString()).commit()) {
                Toast.makeText(context, "No se pudo guardar el identificador de la entrada.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            entrada = nueva
            nueva
        }
        confirmar.isEnabled = false
        cancelar.isEnabled = false
        dialogo.setCancelable(false)
        listOf(unidades, costo, referencia).forEach { it.isEnabled = false }
        fun completar(movimiento: DataSnapshot?, error: DatabaseError?) {
            if (movimiento != null) {
                pendientes.edit().remove(clave).apply()
                Toast.makeText(context, "Entrada registrada · $producto +${solicitud.cantidad}", Toast.LENGTH_LONG).show()
                dialogo.dismiss()
            } else {
                if (error == null) {
                    pendientes.edit().remove(clave).apply()
                    entrada = null
                    confirmar.text = "Registrar entrada"
                    listOf(unidades, costo, referencia).forEach { it.isEnabled = true }
                }
                cancelar.isEnabled = true
                dialogo.setCancelable(true)
                confirmar.isEnabled = true
                Toast.makeText(context,
                    if (error == null) "Revisa que el producto exista y que el nuevo saldo sea válido."
                    else "No se pudo confirmar la entrada. Reintenta desde este formulario.",
                    Toast.LENGTH_LONG).show()
            }
        }
        if (esReintento) {
            database.child(ENTRADAS_INVENTARIO).child(solicitud.id).get()
                .addOnSuccessListener {
                    if (it.exists()) completar(it, null)
                    else database.registrarEntrada(solicitud, ::completar)
                }
                .addOnFailureListener { database.registrarEntrada(solicitud, ::completar) }
        } else {
            database.registrarEntrada(solicitud, ::completar)
        }
    }
}

internal fun mostrarFormularioFiltros(context: Context, actual: FiltrosMovimientos, aplicar: (FiltrosMovimientos) -> Unit) {
    val campos = camposInventario(context)
    val producto = campos.campo("Producto o código").apply { setText(actual.producto) }
    val responsable = campos.campo("Responsable o ID").apply { setText(actual.responsable) }
    val tipos = listOf("TODAS", "VENTAS", "ENTRADAS", "ALTAS", "EDICIONES", "CODIGOS", "AJUSTES", "ANULACIONES", "UMBRAL")
    val tipo = Spinner(context).apply {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item,
            listOf("Todos los movimientos", "Ventas de productos", "Entradas de mercancía", "Productos creados",
                "Ediciones de productos", "Cambios de código", "Ajustes y devoluciones", "Bajas y anulaciones", "Alertas 5 → 4"))
        setSelection(tipos.indexOf(actual.tipo).coerceAtLeast(0))
        campos.addView(this)
    }
    val zona = TimeZone.getTimeZone("America/La_Paz")
    val formato = formatoAuditoria("dd/MM/yyyy")
    var desde = actual.desde
    var hasta = actual.hastaExclusivo?.minus(1)
    fun fecha(etiqueta: String, valor: () -> Long?, seleccionar: (Long) -> Unit) {
        val boton = Button(context)
        fun actualizar() {
            boton.text = "$etiqueta ${valor()?.let { formato.format(Date(it)) } ?: "cualquier fecha"}"
        }
        actualizar()
        campos.addView(boton)
        boton.setOnClickListener {
            val cal = Calendar.getInstance(zona)
            valor()?.let { cal.timeInMillis = it }
            DatePickerDialog(context, { _, anio, mes, dia ->
                cal.clear()
                cal.set(anio, mes, dia)
                seleccionar(cal.timeInMillis)
                actualizar()
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }
    }
    fecha("Desde", { desde }) { desde = it }
    fecha("Hasta", { hasta }) { hasta = it }
    val dialogo = AlertDialog.Builder(context)
        .setTitle("Filtros de movimientos")
        .setView(campos)
        .setNegativeButton("Cancelar", null)
        .setNeutralButton("Limpiar") { _, _ -> aplicar(FiltrosMovimientos()) }
        .setPositiveButton("Aplicar", null)
        .show()
    dialogo.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val finExclusivo = hasta?.let {
            Calendar.getInstance(zona).apply {
                timeInMillis = it
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.DATE, 1)
            }.timeInMillis
        }
        if (desde != null && finExclusivo != null && desde!! >= finExclusivo) {
            Toast.makeText(context, "La fecha inicial debe ser anterior o igual a la final.", Toast.LENGTH_LONG).show()
            return@setOnClickListener
        }
        aplicar(FiltrosMovimientos(producto.text.toString().trim(), responsable.text.toString().trim(),
            tipos[tipo.selectedItemPosition], desde, finExclusivo))
        dialogo.dismiss()
    }
}
