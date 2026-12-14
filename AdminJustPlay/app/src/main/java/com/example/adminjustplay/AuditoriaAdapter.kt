package com.example.adminjustplay

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

enum class TipoAuditoriaEvento {
    VENTA,
    SALA_INICIO,
    MODIFICACION,
    FINALIZACION,
    ELIMINACION,
    EGRESO,
    PRODUCTO
}

data class AuditoriaEvento(
    val id: String = "",
    val tipo: TipoAuditoriaEvento = TipoAuditoriaEvento.VENTA,
    val categoria: String = "",
    val tituloBadge: String = "🛒 VENTA",
    val usuarioNombre: String = "Personal",
    val usuarioRol: String = "Empleado",
    val dispositivo: String = "",
    val fechaHora: String = "",
    val timestamp: Long = 0L,
    val elemento: String = "",
    val cliente: String = "",
    val celular: String? = null,
    val monto: Double = 0.0,
    val metodoPago: String = "",
    val comprobanteUri: String? = null,
    val detalles: String = "",
    val stockAnterior: Long? = null,
    val stockActual: Long? = null,
    val accion: String = "",
    val referencia: String = "",
    val codigoProducto: String = "",
    val usuarioId: String = "",
    val codigosRelacionados: List<String> = emptyList(),
    val camposModificados: Set<String> = emptySet(),
    val terminalId: String = "",
    val esProducto: Boolean = false
)


class AuditoriaAdapter(
    private val onVerComprobante: (AuditoriaEvento) -> Unit
) : ListAdapter<AuditoriaEvento, AuditoriaAdapter.AuditoriaViewHolder>(diff) {

    class AuditoriaViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val accion: TextView = view.findViewById(R.id.tvAuditBadgeTipo)
        val fecha: TextView = view.findViewById(R.id.tvAuditFechaHora)
        val usuario: TextView = view.findViewById(R.id.tvAuditUsuario)
        val dispositivo: TextView = view.findViewById(R.id.tvAuditDispositivo)
        val elemento: TextView = view.findViewById(R.id.tvAuditElemento)
        val cliente: TextView = view.findViewById(R.id.tvAuditCliente)
        val monto: TextView = view.findViewById(R.id.tvAuditMontoPago)
        val detalles: TextView = view.findViewById(R.id.tvAuditDetalles)
        val stock: TextView = view.findViewById(R.id.tvAuditStock)
        val comprobante: TextView = view.findViewById(R.id.btnVerComprobanteAudit)

        fun mostrar(campo: TextView, valor: String) {
            campo.text = valor
            campo.visibility = if (valor.isBlank()) View.GONE else View.VISIBLE
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AuditoriaViewHolder =
        AuditoriaViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_auditoria_evento, parent, false))

    override fun onBindViewHolder(holder: AuditoriaViewHolder, position: Int) {
        val evento = getItem(position)
        holder.accion.text = evento.tituloBadge
        val color = when (evento.tipo) {
            TipoAuditoriaEvento.ELIMINACION, TipoAuditoriaEvento.EGRESO -> "#FF9F9F"
            TipoAuditoriaEvento.MODIFICACION -> "#FFD480"
            TipoAuditoriaEvento.VENTA -> "#A2E4BD"
            else -> "#A7D8FF"
        }
        holder.accion.setTextColor(Color.parseColor(color))
        holder.elemento.text = evento.elemento
        val rol = evento.usuarioRol.takeIf { it.isNotBlank() && it != "Venta" }?.let { " · $it" }.orEmpty()
        val identificador = evento.usuarioId.takeIf { it.isNotBlank() }?.let { " · ID $it" }.orEmpty()
        holder.usuario.text = when {
            !evento.esProducto -> "Por ${evento.usuarioNombre.ifBlank { "Autor sin registrar" }}$rol$identificador"
            evento.usuarioNombre.isNotBlank() -> "Responsable · ${evento.usuarioNombre}$rol$identificador"
            evento.usuarioRol == "POS Desktop" && evento.dispositivo.isNotBlank() -> "Terminal · ${evento.dispositivo}"
            else -> "Responsable sin registrar"
        }
        holder.fecha.text = evento.fechaHora.ifBlank { "Fecha y hora sin registrar" }
        val delta = evento.variacionStock
        val stock = if (delta != null) {
            val cambio = when {
                delta > 0 -> "+$delta"
                delta < 0 -> delta.toString()
                else -> "sin cambio"
            }
            "Stock  ${evento.stockAnterior} → ${evento.stockActual}  ($cambio)"
        } else ""
        holder.stock.setTextColor(Color.parseColor(when {
            delta == null || delta == 0L -> "#E3F7FE"
            delta > 0 -> "#A2E4BD"
            else -> "#FFD480"
        }))
        holder.mostrar(holder.stock, stock)
        holder.mostrar(holder.cliente, evento.cliente.takeIf { it.isNotBlank() }?.let {
            val celular = evento.celular?.takeIf { it.isNotBlank() && it != "S/N" }
            listOfNotNull("Cliente $it", celular).joinToString(" · ")
        }.orEmpty())
        holder.mostrar(holder.monto, if (evento.metodoPago.isNotBlank()) {
            "Importe ${evento.monto} Bs · ${evento.metodoPago}"
        } else "")
        val referencia = evento.referencia.takeIf { it.isNotBlank() }?.let { "Referencia $it" }
        holder.mostrar(holder.detalles, listOfNotNull(evento.detalles.takeIf { it.isNotBlank() }, referencia).joinToString("\n"))
        val principalEsTerminal = evento.esProducto && evento.usuarioNombre.isBlank() && evento.usuarioRol == "POS Desktop"
        val equipo = evento.dispositivo.takeIf { it.isNotBlank() && !principalEsTerminal }?.let { "Dispositivo $it" }
        val terminal = evento.terminalId.takeIf { it.isNotBlank() }?.let { "ID de terminal $it" }
        holder.mostrar(holder.dispositivo, listOfNotNull(equipo, terminal).joinToString(" · "))
        holder.comprobante.visibility = if (evento.comprobanteUri.isNullOrBlank()) View.GONE else View.VISIBLE
        holder.comprobante.setOnClickListener { onVerComprobante(evento) }
    }

    companion object {
        private val diff = object : DiffUtil.ItemCallback<AuditoriaEvento>() {
            override fun areItemsTheSame(old: AuditoriaEvento, new: AuditoriaEvento): Boolean =
                old.id == new.id && old.accion == new.accion

            override fun areContentsTheSame(old: AuditoriaEvento, new: AuditoriaEvento): Boolean = old == new
        }
    }
}
