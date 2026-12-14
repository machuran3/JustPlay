package com.justplay.pos.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.justplay.pos.core.models.Reservation
import com.justplay.pos.core.models.Room
import com.justplay.pos.core.models.RoomState
import com.justplay.pos.core.models.SessionRecord
import com.justplay.pos.services.ReservationScheduleAllocator
import com.justplay.pos.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun ScheduleDashboardPanel(
    rooms: List<Room>,
    reservations: List<Reservation>,
    records: List<SessionRecord> = emptyList(),
    selectedDate: String,
    categoryFilter: String,
    onDateChange: (String) -> Unit,
    onCategoryFilterChange: (String) -> Unit,
    onRoomClick: (Room) -> Unit,
    onRefresh: () -> Unit
) {
    val sdfDay = remember { SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()) }
    val todayStr = remember { sdfDay.format(Date()) }

    val tomorrowStr = remember {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, 1)
        sdfDay.format(cal.time)
    }

    val yesterdayStr = remember {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -1)
        sdfDay.format(cal.time)
    }

    fun extractRoomNumber(name: String, id: Int): Int {
        val num = Regex("""\d+""").find(name)?.value?.toIntOrNull()
        return num ?: id
    }

    // Filtrar salas según categoría y ordenar secuencialmente empezando por Sala 1..N
    val filteredRooms = remember(rooms, categoryFilter) {
        val baseList = when (categoryFilter) {
            "MINICINE" -> rooms.filter { it.categoria == "Minicine" }
            "VOLANTES" -> rooms.filter { it.categoria == "Autitos" }
            "JUST_DANCE" -> rooms.filter { it.categoria == "Just Dance" }
            else -> rooms
        }
        baseList.sortedWith(compareBy({ extractRoomNumber(it.nombre, it.id) }, { it.id }))
    }

    // Normalizador de fechas para comparar dd/MM/yyyy con dd-MM-yyyy y yyyy-MM-dd
    val isAllDates = selectedDate == "TODAS"
    val currentDateStr = if (selectedDate.isBlank()) todayStr else selectedDate
    val normCurrentDate = remember(currentDateStr) { normalizeDate(currentDateStr) }

    // Filtrar reservas por fecha y categoría (o ver todas si isAllDates es true)
    val filteredReservations = remember(reservations, normCurrentDate, categoryFilter, isAllDates) {
        reservations.filter { res ->
            // Excluir ventas de mostrador si se registraron en reservas
            val isVenta = res.tipoSala.contains("Mostrador", ignoreCase = true) ||
                          res.tipoSala.contains("Venta Directa", ignoreCase = true) ||
                          res.nombre.contains("Venta Mostrador", ignoreCase = true)
            if (isVenta) return@filter false

            val resNormDate = normalizeDate(res.fecha)
            val matchDate = isAllDates || res.fecha.isBlank() || resNormDate == normCurrentDate || res.fecha == currentDateStr || res.fecha == currentDateStr.replace("/", "-")
            
            val isAutitos = res.tipoSala.contains("Aut", ignoreCase = true) || 
                            res.tipoSala.contains("Volante", ignoreCase = true) || 
                            res.tipoSala.contains("Car", ignoreCase = true) || 
                            res.tipoSala.contains("Simulador", ignoreCase = true) || 
                            res.cantidadVolantes > 1
            val isDance = res.tipoSala.contains("Dance", ignoreCase = true)
            val isMinicine = res.tipoSala.contains("Cine", ignoreCase = true) || 
                             res.tipoSala.contains("Minicine", ignoreCase = true) || 
                             res.tipoSala.contains("Sala", ignoreCase = true) || 
                             (!isAutitos && !isDance)

            val matchCat = when (categoryFilter) {
                "MINICINE" -> isMinicine
                "VOLANTES" -> isAutitos
                "JUST_DANCE" -> isDance
                else -> true
            }
            matchDate && matchCat
        }
    }

    // Filtrar registros finalizados del día por fecha y categoría (no borrados)
    val filteredRecords = remember(records, normCurrentDate, categoryFilter, isAllDates) {
        records.filter { rec ->
            if (rec.eliminado) return@filter false
            // Excluir ventas de mostrador / ventas de snacks del tablero de reservas
            val isVentaMostrador = rec.tipo.contains("Venta", ignoreCase = true) ||
                                  rec.nombreElemento.contains("Mostrador", ignoreCase = true) ||
                                  rec.nombreElemento.contains("Venta Directa", ignoreCase = true) ||
                                  rec.nombreElemento.contains("Snack", ignoreCase = true)
            if (isVentaMostrador && !rec.nombreElemento.contains("Sala", ignoreCase = true) && !rec.nombreElemento.contains("Cine", ignoreCase = true)) {
                return@filter false
            }

            val recDate = rec.extraerFecha()
            val recNormDate = normalizeDate(recDate)
            val matchDate = isAllDates || recDate.isBlank() || recNormDate == normCurrentDate || recDate == currentDateStr || recDate == currentDateStr.replace("/", "-")
            
            val isAutitos = rec.nombreElemento.contains("Aut", ignoreCase = true) || 
                            rec.nombreElemento.contains("Volante", ignoreCase = true) || 
                            rec.nombreElemento.contains("Car", ignoreCase = true) || 
                            rec.nombreElemento.contains("Simulador", ignoreCase = true) || 
                            (rec.cantidadVolantes != null && rec.cantidadVolantes > 1)
            val isDance = rec.nombreElemento.contains("Dance", ignoreCase = true)
            val isMinicine = rec.nombreElemento.contains("Cine", ignoreCase = true) || 
                             rec.nombreElemento.contains("Minicine", ignoreCase = true) || 
                             rec.nombreElemento.contains("Sala", ignoreCase = true) || 
                             rec.nombreElemento.contains("Consumo Sala", ignoreCase = true)

            val matchCat = when (categoryFilter) {
                "MINICINE" -> isMinicine
                "VOLANTES" -> isAutitos
                "JUST_DANCE" -> isDance
                else -> true
            }
            matchDate && matchCat
        }
    }

    // Métricas para KPI
    val activeOccupiedRooms = rooms.filter { it.estado == RoomState.OCUPADA }
    val nextEndingRoom = activeOccupiedRooms.minByOrNull { it.endTimeMillis ?: Long.MAX_VALUE }
    val totalVolantesInUse = activeOccupiedRooms.filter { it.categoria == "Autitos" }.size

    val countCines = remember(rooms) { rooms.count { it.categoria == "Minicine" } }
    val countVolantes = remember(rooms) { rooms.count { it.categoria == "Autitos" } }
    val countDance = remember(rooms) { rooms.count { it.categoria == "Just Dance" } }

    var exportNotification by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(16.dp)
    ) {
        // 1. Barra Superior de Control y Filtros
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = SurfaceDark,
            border = androidx.compose.foundation.BorderStroke(1.dp, BorderDark),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Fila 1: Título a la izquierda, Acciones (Vistas, Excel, Refrescar) a la derecha
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.CalendarToday, contentDescription = null, tint = AccentLime, modifier = Modifier.size(20.dp))
                        Text(
                            text = "SALAS POR HORA DE SALIDA",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    // Selector de Vista, Botón Excel y Botón Refrescar
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                try {
                                    val (xlsxRec, _) = com.justplay.pos.services.ExcelReportExporter.exportSessions(records)
                                    val (xlsxRes, _) = com.justplay.pos.services.ExcelReportExporter.exportReservations(reservations)
                                    exportNotification = "✅ Reportes exportados a:\n${xlsxRec.name} y ${xlsxRes.name}\nCarpeta: ${xlsxRec.parentFile?.absolutePath}"
                                } catch (e: Exception) {
                                    exportNotification = "❌ Error al exportar: ${e.message}"
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AccentGreen, contentColor = Color.Black),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text("📊 Excel", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }

                        IconButton(
                            onClick = onRefresh,
                            colors = IconButtonDefaults.iconButtonColors(containerColor = CardDark, contentColor = AccentLime),
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Actualizar", modifier = Modifier.size(18.dp))
                        }
                    }
                }

                HorizontalDivider(color = BorderDark, thickness = 0.5.dp)

                // Fila 2: Filtros de Fecha y Filtros de Categoría con Scroll Horizontal
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Chips de Fecha Rápida (Ayer, Hoy, Mañana, Todas)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val isAyer = !isAllDates && currentDateStr == yesterdayStr
                        FilterChip(
                            selected = isAyer,
                            onClick = { onDateChange(yesterdayStr) },
                            label = { Text("Ayer ($yesterdayStr)", fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AccentLime,
                                selectedLabelColor = Color.Black,
                                containerColor = CardDark,
                                labelColor = TextPrimary
                            )
                        )

                        val isHoy = !isAllDates && currentDateStr == todayStr
                        FilterChip(
                            selected = isHoy,
                            onClick = { onDateChange(todayStr) },
                            label = { Text("Hoy ($todayStr)", fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AccentGreen,
                                selectedLabelColor = Color.Black,
                                containerColor = CardDark,
                                labelColor = TextPrimary
                            )
                        )

                        val isManana = !isAllDates && currentDateStr == tomorrowStr
                        FilterChip(
                            selected = isManana,
                            onClick = { onDateChange(tomorrowStr) },
                            label = { Text("Mañana ($tomorrowStr)", fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AccentLime,
                                selectedLabelColor = Color.Black,
                                containerColor = CardDark,
                                labelColor = TextPrimary
                            )
                        )

                        FilterChip(
                            selected = isAllDates,
                            onClick = { onDateChange(if (isAllDates) todayStr else "TODAS") },
                            label = { Text("📅 Todas (${reservations.size})", fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF64B5F6),
                                selectedLabelColor = Color.Black,
                                containerColor = CardDark,
                                labelColor = TextPrimary
                            )
                        )
                    }

                    VerticalDivider(modifier = Modifier.height(24.dp), color = BorderDark)

                    // Selector de Categoría
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "TODOS" to "🎮 Todos (${rooms.size})",
                            "MINICINE" to "🎬 Cines ($countCines)",
                            "VOLANTES" to "🏎️ Volantes ($countVolantes)",
                            "JUST_DANCE" to "💃 Dance ($countDance)"
                        ).forEach { (key, label) ->
                            val isSelected = categoryFilter == key
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (isSelected) AccentLime else CardDark,
                                border = androidx.compose.foundation.BorderStroke(1.dp, if (isSelected) AccentLime else BorderDark),
                                modifier = Modifier.clickable { onCategoryFilterChange(key) }
                            ) {
                                Text(
                                    text = label,
                                    color = if (isSelected) Color.Black else TextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        if (exportNotification != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                color = Color(0xFF14291D),
                shape = RoundedCornerShape(8.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, AccentGreen),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = exportNotification ?: "",
                        color = AccentLime,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { exportNotification = null }, modifier = Modifier.size(24.dp)) {
                        Text("✕", color = TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 2. Tarjetas de Resumen KPI (Responsive: Scroll horizontal si la pantalla es estrecha / media)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Card 1: Salas Ocupadas Ahora
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = CardDark,
                border = androidx.compose.foundation.BorderStroke(1.dp, if (activeOccupiedRooms.isNotEmpty()) AccentGreen else BorderDark),
                modifier = Modifier.widthIn(min = 170.dp).weight(1f, fill = false)
            ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("🟢", fontSize = 20.sp)
                    Column {
                        Text("SALAS EN SESIÓN", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text("${activeOccupiedRooms.size} activas", color = if (activeOccupiedRooms.isNotEmpty()) AccentGreen else TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
            }

            // Card 2: Próxima Salida
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = CardDark,
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderDark),
                modifier = Modifier.widthIn(min = 210.dp).weight(1.3f, fill = false)
            ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("⏱️", fontSize = 20.sp)
                    Column {
                        Text("PRÓXIMA SALIDA", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        val proxTxt = if (nextEndingRoom != null) {
                            "${nextEndingRoom.nombre} (${nextEndingRoom.obtenerHoraSalidaFormateada()}) [${nextEndingRoom.formatearTiempoRestante()}]"
                        } else "Sin salidas pendientes"
                        Text(proxTxt, color = AccentLime, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            // Card 3: Reservas para la Fecha Seleccionada
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = CardDark,
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderDark),
                modifier = Modifier.widthIn(min = 180.dp).weight(1f, fill = false)
            ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("📅", fontSize = 20.sp)
                    Column {
                        Text("RESERVAS ($currentDateStr)", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text("${filteredReservations.size} agendadas", color = Color(0xFF64B5F6), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
            }

            // Card 4: Volantes / Autitos
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = CardDark,
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderDark),
                modifier = Modifier.widthIn(min = 180.dp).weight(1f, fill = false)
            ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("🏎️", fontSize = 20.sp)
                    Column {
                        Text("VOLANTES EN PISTA", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        val resVolantes = filteredReservations.sumOf { it.cantidadVolantes }
                        Text("$totalVolantesInUse activos | $resVolantes res.", color = WarningYellow, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Precomputar asignación secuencial inteligente de reservas a salas (SOLID)
        val reservationAssignments = remember(filteredRooms, filteredReservations, filteredRecords, currentDateStr == todayStr) {
            ReservationScheduleAllocator.computeAssignments(
                rooms = filteredRooms,
                reservations = filteredReservations,
                records = filteredRecords,
                isToday = currentDateStr == todayStr
            )
        }

        // 3. Contenido Principal: Lista Ordenada de Salas (Pronta a salir -> Última) + Reservas al lado
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = SurfaceDark,
            border = androidx.compose.foundation.BorderStroke(1.dp, BorderDark),
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            ScheduleExitOrderListView(
                rooms = filteredRooms,
                reservations = filteredReservations,
                isAllDates = isAllDates,
                today = todayStr,
                reservationAssignments = reservationAssignments,
                onRoomClick = onRoomClick
            )
        }
    }
}

/**
 * 📋 Lista de Salas ordenadas desde la más pronta a salir hasta la última,
 * mostrando al lado la(s) reserva(s) próxima(s) asignada(s).
 * Ejemplo: Sala 12: 16:40 -> Juan (16:00)
 */
@Composable
private fun ScheduleExitOrderListView(
    rooms: List<Room>,
    reservations: List<Reservation>,
    isAllDates: Boolean,
    today: String,
    reservationAssignments: Map<String, List<Int>>,
    onRoomClick: (Room) -> Unit
) {
    fun roomExitSortKey(room: Room): Long {
        if (room.estado != RoomState.OCUPADA) return Long.MAX_VALUE
        val end = room.endTimeMillis
        if (end != null && end > 0L) return end
        val horaFin = room.horaFinProgramada
        if (!horaFin.isNullOrBlank() && horaFin != "Libre" && horaFin != "Tiempo por asignar") {
            val mins = parseTimeToMinutes(horaFin)
            if (mins != null) {
                val cal = Calendar.getInstance()
                cal.set(Calendar.HOUR_OF_DAY, mins / 60)
                cal.set(Calendar.MINUTE, mins % 60)
                cal.set(Calendar.SECOND, 0)
                return cal.timeInMillis
            }
        }
        return Long.MAX_VALUE - 1L // Ocupada con "Tiempo por asignar"
    }

    val occupiedOrdered = remember(rooms) {
        rooms.filter { it.estado == RoomState.OCUPADA }
            .sortedBy { roomExitSortKey(it) }
    }
    val otherRooms = remember(rooms) {
        rooms.filter { it.estado != RoomState.OCUPADA }
    }

    val sortedReservations = remember(reservations) {
        reservations.sortedWith(
            compareBy(
                { normalizeDate(it.fecha) },
                { parseTimeToMinutes(it.horaProgramada) ?: Int.MAX_VALUE }
            )
        )
    }

    val pendingReservations = sortedReservations.filterNot { it.asistio }
    val roomToReservations = mutableMapOf<Int, MutableList<Reservation>>()
    val unmatched = mutableListOf<Reservation>()
    val roomsById = rooms.associateBy { it.id }
    for (reservation in pendingReservations) {
        val assigned = reservationAssignments[reservation.idFirebase].orEmpty().mapNotNull(roomsById::get)
        val category = assigned.firstOrNull()?.categoria ?: when {
            reservation.tipoSala.contains("cine", ignoreCase = true) ||
                reservation.tipoSala.startsWith("Sala", ignoreCase = true) -> "Minicine"
            reservation.tipoSala.contains("car", ignoreCase = true) ||
                reservation.tipoSala.contains("volante", ignoreCase = true) -> "Autitos"
            reservation.tipoSala.equals("JustDance", ignoreCase = true) -> "Just Dance"
            else -> reservation.tipoSala
        }
        val exits = occupiedOrdered.filter {
            it.categoria.equals(category, ignoreCase = true) && roomExitSortKey(it) < Long.MAX_VALUE - 1
        }
        val isToday = reservation.fecha.isBlank() || normalizeDate(reservation.fecha) == today
        val pickByExit = isToday && reservation.tipoSala.none { it.isDigit() } && reservation.cantidadVolantes <= 1
        val nearest = if (pickByExit) {
            exits.firstOrNull { it.id !in roomToReservations } ?: exits.firstOrNull()
        } else null
        val targets = if (nearest == null) assigned else listOf(nearest)
        if (targets.isEmpty()) unmatched.add(reservation)
        for (room in targets) roomToReservations.getOrPut(room.id) { mutableListOf() }.add(reservation)
    }

    Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
        // Cabecera informativa
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF1E2337), RoundedCornerShape(8.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("SALA / RECURSO", color = AccentLime, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.1f))
            Text("HORA SALIDA / ESTADO", color = AccentLime, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.2f))
            Text("CLIENTE ACTUAL", color = AccentLime, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.1f))
            Text("➔  PRÓXIMA RESERVA ASIGNADA", color = Color(0xFF64B5F6), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(2f))
        }

        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (occupiedOrdered.isEmpty() && otherRooms.isEmpty()) {
                item {
                    Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("No hay salas configuradas en esta categoría.", color = TextSecondary, fontSize = 13.sp)
                    }
                }
            }

            if (occupiedOrdered.isNotEmpty()) {
                item {
                    Text(
                        text = "⏱️ SALAS POR LIBERARSE (De la más pronta a salir hasta la última)",
                        color = AccentGreen,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }

                items(occupiedOrdered, key = { "occ_${it.id}" }) { room ->
                    val pairedRes = roomToReservations[room.id].orEmpty()
                    val catIcon = when (room.categoria) {
                        "Minicine" -> "🎬"
                        "Autitos" -> "🏎️"
                        "Just Dance" -> "💃"
                        else -> "🎮"
                    }
                    val exitTimeStr = room.obtenerHoraSalidaFormateada()
                    val remStr = room.formatearTiempoRestante()
                    val hasPaired = pairedRes.isNotEmpty()

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (hasPaired) Color(0xFF152538) else Color(0xFF14291D),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (hasPaired) Color(0xFF42A5F5) else AccentGreen.copy(alpha = 0.6f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onRoomClick(room) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // 1. Sala
                            Column(modifier = Modifier.weight(1.1f)) {
                                Text(
                                    text = "$catIcon ${room.nombre}",
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                if (room.categoria == "Minicine" && !room.pelicula.isNullOrBlank()) {
                                    Text(
                                        text = room.pelicula,
                                        color = TextSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            // 2. Hora de Salida
                            Column(modifier = Modifier.weight(1.2f)) {
                                Text(
                                    text = "🏁 $exitTimeStr",
                                    color = AccentLime,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Text(
                                    text = if (remStr == "Tiempo por asignar") "Tiempo por asignar" else "Resta: $remStr",
                                    color = if (remStr.contains("Finalizado")) AlertRed else TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            // 3. Cliente Actual
                            Column(modifier = Modifier.weight(1.1f)) {
                                Text(
                                    text = "👤 ${room.cliente?.ifBlank { "Cliente" } ?: "Cliente"}",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            // 4. Próxima Reserva al lado (ej: -> 16:00 Juan)
                            Column(
                                modifier = Modifier.weight(2f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (pairedRes.isEmpty()) {
                                    Text(
                                        text = "Libre después de salir",
                                        color = Color(0xFF6B7280),
                                        fontSize = 11.sp
                                    )
                                } else {
                                    pairedRes.forEach { res ->
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = Color(0xFF1E3A5F),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF64B5F6).copy(alpha = 0.6f))
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                val datePrefix = if (isAllDates && res.fecha.isNotBlank()) "${res.fecha.take(5)} " else ""
                                                Text(
                                                    text = "➔ ${datePrefix}${res.horaProgramada}  |  👤 ${res.nombre}",
                                                    color = Color.White,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    if (res.cantidadVolantes > 1) {
                                                        Text("🏎️ ${res.cantidadVolantes}", color = WarningYellow, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                    }
                                                    if (res.adelanto.isNotBlank()) {
                                                        Text("💰 ${res.adelanto} Bs", color = AccentLime, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (otherRooms.isNotEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "OTRAS SALAS (${otherRooms.size})",
                        color = AccentLime,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }

                items(otherRooms, key = { "avail_${it.id}" }) { room ->
                    val pairedRes = roomToReservations[room.id].orEmpty()
                    val catIcon = when (room.categoria) {
                        "Minicine" -> "🎬"
                        "Autitos" -> "🏎️"
                        "Just Dance" -> "💃"
                        else -> "🎮"
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = CardDark,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (pairedRes.isNotEmpty()) Color(0xFF42A5F5) else BorderDark
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onRoomClick(room) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("$catIcon ${room.nombre}", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.1f))
                            val available = room.estado == RoomState.DISPONIBLE
                            Text(
                                if (available) "Disponible" else "Reservada",
                                color = if (available) AccentGreen else WarningYellow,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1.2f)
                            )
                            Text("-", color = TextSecondary, fontSize = 12.sp, modifier = Modifier.weight(1.1f))
                            Column(modifier = Modifier.weight(2f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (pairedRes.isEmpty()) {
                                    Text("Sin reservas próximas", color = TextMuted, fontSize = 11.sp)
                                } else {
                                    pairedRes.forEach { res ->
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = Color(0xFF1E3A5F),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF64B5F6).copy(alpha = 0.6f))
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                val datePrefix = if (isAllDates && res.fecha.isNotBlank()) "${res.fecha.take(5)} " else ""
                                                Text(
                                                    text = "➔ ${datePrefix}${res.horaProgramada}  |  👤 ${res.nombre}",
                                                    color = Color.White,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                if (res.adelanto.isNotBlank()) {
                                                    Text("💰 ${res.adelanto} Bs", color = AccentLime, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (unmatched.isNotEmpty()) {
                item {
                    Text("Reservas sin sala sugerida", color = AccentLime, fontWeight = FontWeight.Bold)
                }
                items(unmatched) { reservation ->
                    Text(
                        "${reservation.fecha} · ${reservation.horaProgramada} · ${reservation.nombre} (${reservation.tipoSala})",
                        color = TextSecondary
                    )
                }
            }

        }
    }
}

private fun normalizeDate(dateStr: String?): String {
    if (dateStr.isNullOrBlank()) return ""
    val clean = dateStr.trim().replace("-", "/")
    val parts = clean.split("/")
    if (parts.size == 3) {
        if (parts[0].length == 4) {
            // yyyy/MM/dd -> dd/MM/yyyy
            val y = parts[0]
            val m = parts[1].padStart(2, '0')
            val d = parts[2].padStart(2, '0')
            return "$d/$m/$y"
        } else {
            // dd/MM/yyyy
            val d = parts[0].padStart(2, '0')
            val m = parts[1].padStart(2, '0')
            val y = if (parts[2].length == 2) "20" + parts[2] else parts[2]
            return "$d/$m/$y"
        }
    }
    return clean
}

private fun parseTimeToMinutes(timeStr: String?): Int? {
    if (timeStr.isNullOrBlank()) return null
    val clean = timeStr.trim().take(5)
    val parts = clean.split(":")
    if (parts.size < 2) return null
    val h = parts[0].toIntOrNull() ?: return null
    val m = parts[1].toIntOrNull() ?: 0
    return h * 60 + m
}
