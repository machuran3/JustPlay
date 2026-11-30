package com.example.minicine01

import android.app.AlertDialog
import android.graphics.Color
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RegistroAdapter(
    private val listaRegistro: List<RegistroEntry>,
    private val onEliminarRegistro: (RegistroEntry) -> Unit
) : RecyclerView.Adapter<RegistroAdapter.RegistroViewHolder>() {

    companion object {
        fun esRegistroDeHoy(fechaHora: String?): Boolean {
            if (fechaHora.isNullOrBlank()) return false
            val hoy = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date())
            val parteFecha = fechaHora.trim().substringBefore(" ").replace("-", "/")
            val partes = parteFecha.split("/")
            val fechaNorm = if (partes.size == 3 && partes[0].length == 4) {
                "${partes[2].padStart(2, '0')}/${partes[1].padStart(2, '0')}/${partes[0]}"
            } else if (partes.size == 3) {
                "${partes[0].padStart(2, '0')}/${partes[1].padStart(2, '0')}/${partes[2]}"
            } else parteFecha
            return fechaNorm == hoy
        }
    }

    class RegistroViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvRegFechaHora: TextView = view.findViewById(R.id.tvRegFechaHora)
        val tvRegMetodoPago: TextView = view.findViewById(R.id.tvRegMetodoPago)
        val tvRegTitulo: TextView = view.findViewById(R.id.tvRegTitulo)
        val tvRegCliente: TextView = view.findViewById(R.id.tvRegCliente)
        val tvRegDetalles: TextView = view.findViewById(R.id.tvRegDetalles)
        val tvRegVolantes: TextView = view.findViewById(R.id.tvRegVolantes)
        val tvRegPedidos: TextView = view.findViewById(R.id.tvRegPedidos)
        val tvRegTotal: TextView = view.findViewById(R.id.tvRegTotal)
        val btnVerComprobante: TextView = view.findViewById(R.id.btnVerComprobanteRegistro)
        val btnEliminarRegistro: TextView = view.findViewById(R.id.btnEliminarRegistro)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RegistroViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_registro, parent, false)
        return RegistroViewHolder(view)
    }

    override fun onBindViewHolder(holder: RegistroViewHolder, position: Int) {
        val registro = listaRegistro[position]

        // Fecha y hora real del registro
        holder.tvRegFechaHora.text = registro.fechaHora

        // Cliente y celular
        val textoCliente = if (!registro.celular.isNullOrEmpty() && registro.celular != "S/N") {
            "👤 Cliente: ${registro.cliente} (Cel: ${registro.celular})"
        } else {
            "👤 Cliente: ${registro.cliente}"
        }
        holder.tvRegCliente.text = textoCliente

        if (registro.tipo.equals("Egreso", ignoreCase = true) || registro.nombreElemento.startsWith("Egreso", ignoreCase = true)) {
            holder.tvRegTitulo.text = "💸 ${registro.nombreElemento}"
            holder.tvRegDetalles.text = "Detalle: ${registro.cliente} | Registrado por: ${registro.creadoPor ?: "Personal"}"
            holder.tvRegPedidos.text = "Gasto Operativo / Salida de Caja"
            holder.tvRegTotal.text = "Egreso: -${registro.totalCobrado} Bs"
            holder.tvRegTotal.setTextColor(Color.parseColor("#FF5252"))
        } else if (registro.tipo.equals("Consumo", ignoreCase = true)) {
            val nombreLimpio = registro.nombreElemento.replace("Consumo ", "").trim()
            holder.tvRegTitulo.text = "🍿 Consumo $nombreLimpio"
            holder.tvRegDetalles.text = "Película/Juego: ${registro.peliculaJuego ?: "N/A"} | Tiempo: ${registro.tiempoConfigurado ?: "N/A"}"
            holder.tvRegPedidos.text = "Pedidos: ${if (registro.pedidos.isEmpty()) "Ninguno" else registro.pedidos}"
            holder.tvRegTotal.text = "Total: ${registro.totalCobrado} Bs"
            holder.tvRegTotal.setTextColor(Color.parseColor("#00E676"))
        } else if (registro.tipo.equals("Venta Directa", ignoreCase = true)) {
            holder.tvRegTitulo.text = "🛒 Venta de Mostrador"
            holder.tvRegDetalles.text = "Película/Juego: ${registro.peliculaJuego ?: "N/A"} | Tiempo: ${registro.tiempoConfigurado ?: "N/A"}"
            holder.tvRegPedidos.text = "Pedidos: ${if (registro.pedidos.isEmpty()) "Ninguno" else registro.pedidos}"
            holder.tvRegTotal.text = "Total: ${registro.totalCobrado} Bs"
            holder.tvRegTotal.setTextColor(Color.parseColor("#00E676"))
        } else {
            holder.tvRegTitulo.text = "${registro.tipo} - ${registro.nombreElemento}"
            holder.tvRegDetalles.text = "Película/Juego: ${registro.peliculaJuego ?: "N/A"} | Tiempo: ${registro.tiempoConfigurado ?: "N/A"}"
            holder.tvRegPedidos.text = "Pedidos: ${if (registro.pedidos.isEmpty()) "Ninguno" else registro.pedidos}"
            holder.tvRegTotal.text = "Total: ${registro.totalCobrado} Bs"
            holder.tvRegTotal.setTextColor(Color.parseColor("#00E676"))
        }

        // Método de pago
        val metodo = when {
            registro.metodoPago.startsWith("Mixto", ignoreCase = true) -> "💵📱 ${registro.metodoPago}"
            registro.metodoPago.equals("QR", ignoreCase = true) -> "📱 QR"
            else -> "💵 Efectivo"
        }
        holder.tvRegMetodoPago.text = metodo

        // Volantes
        if (registro.cantidadVolantes != null && registro.cantidadVolantes!! > 0) {
            holder.tvRegVolantes.visibility = View.VISIBLE
            holder.tvRegVolantes.text = "🏎️ Volantes: ${registro.cantidadVolantes}"
        } else {
            holder.tvRegVolantes.visibility = View.GONE
        }

        val esDeHoy = esRegistroDeHoy(registro.fechaHora)

        // Comprobante QR
        if (!registro.comprobanteUri.isNullOrEmpty()) {
            holder.btnVerComprobante.visibility = View.VISIBLE
            holder.btnVerComprobante.setOnClickListener {
                ImageUtils.mostrarDialogoVerComprobante(
                    holder.itemView.context,
                    registro.comprobanteUri!!,
                    "Comprobante: ${registro.nombreElemento} (${registro.cliente})"
                ) { nuevaCadena ->
                    if (!esDeHoy) {
                        Toast.makeText(
                            holder.itemView.context,
                            "🔒 Solo el Administrador puede modificar comprobantes de días pasados.",
                            Toast.LENGTH_LONG
                        ).show()
                        return@mostrarDialogoVerComprobante
                    }
                    registro.comprobanteUri = nuevaCadena
                    if (registro.idFirebase.isNotEmpty()) {
                        com.google.firebase.database.FirebaseDatabase.getInstance().reference
                            .child("registros")
                            .child(registro.idFirebase)
                            .child("comprobanteUri")
                            .setValue(nuevaCadena)
                    }
                    if (nuevaCadena.isNullOrEmpty()) {
                        holder.btnVerComprobante.visibility = View.GONE
                    }
                }
            }
        } else {
            holder.btnVerComprobante.visibility = View.GONE
        }

        if (!esDeHoy) {
            holder.btnEliminarRegistro.text = "🔒 Pasado"
            holder.btnEliminarRegistro.setTextColor(Color.parseColor("#78829C"))
        } else {
            holder.btnEliminarRegistro.text = "🗑️ Eliminar"
            holder.btnEliminarRegistro.setTextColor(Color.parseColor("#FF5252"))
        }

        holder.btnEliminarRegistro.setOnClickListener {
            val context = holder.itemView.context
            if (!esDeHoy) {
                Toast.makeText(
                    context,
                    "🔒 Bloqueado: Solo el Administrador puede eliminar o modificar registros de días anteriores.",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }

            val input = EditText(context).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                hint = "Código de seguridad"
            }

            AlertDialog.Builder(context)
                .setTitle("Eliminar Registro")
                .setMessage("Esta acción no se puede deshacer. Ingresa el código de confirmación:")
                .setView(input)
                .setPositiveButton("Eliminar") { dialog, _ ->
                    val codigo = input.text.toString()
                    val pinAsignado = PresenciaManager.obtenerPinUsuario(context)
                    if (codigo == "0001" || codigo == pinAsignado) {
                        onEliminarRegistro(registro)
                        Toast.makeText(context, "Registro eliminado exitosamente", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "PIN o Código incorrecto", Toast.LENGTH_LONG).show()
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("Cancelar") { dialog, _ -> dialog.dismiss() }
                .show()
        }
    }

    override fun getItemCount() = listaRegistro.size
}
