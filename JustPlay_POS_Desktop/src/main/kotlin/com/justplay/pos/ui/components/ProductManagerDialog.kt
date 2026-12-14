package com.justplay.pos.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.justplay.pos.core.models.Product
import com.justplay.pos.ui.theme.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProductManagerDialog(
    initialProduct: Product?,
    prefillBarcode: String = "",
    existingProducts: List<Product> = emptyList(),
    workerPermissions: com.justplay.pos.ui.state.WorkerPermissions = com.justplay.pos.ui.state.WorkerPermissions(),
    isSaving: Boolean,
    saveError: String?,
    onSaveProduct: (Product) -> Unit,
    onDeleteProduct: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val canEditInfo = if (initialProduct == null) workerPermissions.crearProducto else workerPermissions.editarProducto
    val canEditStock = if (initialProduct == null) workerPermissions.crearProducto else workerPermissions.ajustarStock
    val canDelete = initialProduct != null && workerPermissions.eliminarProducto
    var barcode by remember { mutableStateOf(initialProduct?.barcode ?: prefillBarcode) }
    var companyCode by remember { mutableStateOf(initialProduct?.companyCode.orEmpty()) }
    var name by remember { mutableStateOf(initialProduct?.name ?: "") }
    
    val initialGramajeRaw = initialProduct?.gramaje?.trim() ?: ""
    val unitRegex = remember { Regex("""(?i)^([\d.,]+)\s*([a-zA-ZáéíóúÁÉÍÓÚ]+)?$""") }
    val initialMatch = remember { unitRegex.find(initialGramajeRaw) }
    val isInitialOnlyUnit = initialGramajeRaw.equals("u", ignoreCase = true) || initialGramajeRaw.equals("unidad", ignoreCase = true)
    var gramajeQty by remember {
        mutableStateOf(
            when {
                isInitialOnlyUnit -> ""
                initialMatch != null -> initialMatch.groupValues.getOrNull(1) ?: ""
                else -> initialGramajeRaw
            }
        )
    }
    var selectedUnit by remember {
        val parsedUnit = initialMatch?.groupValues?.getOrNull(2)?.lowercase() ?: ""
        mutableStateOf(
            when {
                isInitialOnlyUnit -> "u"
                parsedUnit.startsWith("ml") -> "ml"
                parsedUnit.startsWith("l") -> "L"
                parsedUnit.startsWith("kg") || parsedUnit.startsWith("kilo") -> "kg"
                parsedUnit.startsWith("g") || parsedUnit.startsWith("gr") -> "g"
                parsedUnit.startsWith("u") || parsedUnit.startsWith("pza") -> "u"
                initialGramajeRaw.isBlank() -> "ml"
                else -> "Otro"
            }
        )
    }
    var customUnitText by remember {
        mutableStateOf(if (selectedUnit == "Otro") (initialMatch?.groupValues?.getOrNull(2) ?: "") else "")
    }

    val effectiveGramaje = remember(gramajeQty, selectedUnit, customUnitText) {
        val q = gramajeQty.trim()
        val u = if (selectedUnit == "Otro") customUnitText.trim() else selectedUnit
        when {
            selectedUnit == "u" -> if (q.isBlank()) "u" else "$q u"
            selectedUnit == "Otro" -> when {
                u.isBlank() -> ""
                q.isBlank() -> u
                else -> "$q $u"
            }
            else -> if (q.isBlank()) "" else "$q $u"
        }
    }
    val isGramajeValid = effectiveGramaje.isNotBlank()

    var category by remember { mutableStateOf(initialProduct?.category ?: "Snacks") }
    var price by remember { mutableStateOf(initialProduct?.unitPrice?.toString() ?: "10.0") }
    var costPrice by remember { mutableStateOf(initialProduct?.costPrice?.toString() ?: "5.0") }
    var stockInput by remember { mutableStateOf(initialProduct?.currentStock?.toString() ?: "50") }
    var minStock by remember { mutableStateOf(initialProduct?.minStockAlert?.toString() ?: "5") }
    var unitOfMeasure by remember { mutableStateOf(initialProduct?.unitOfMeasure ?: "Unidad") }

    val cleanBarcode = barcode.trim()
    val cleanName = name.trim()

    val parsedPrice = price.toDoubleOrNull() ?: 0.0
    val parsedCost = costPrice.toDoubleOrNull() ?: 0.0
    // Validación: El precio de venta debe ser estrictamente mayor al costo de compra
    val isCostInvalid = price.isNotBlank() && costPrice.isNotBlank() && (parsedCost >= parsedPrice)

    val baseStock = initialProduct?.currentStock ?: 0
    val calculatedStock = remember(stockInput, baseStock) {
        val s = stockInput.trim()
        when {
            s.startsWith("+") -> {
                val delta = s.removePrefix("+").trim().toIntOrNull() ?: 0
                baseStock + delta
            }
            s.contains("+") -> {
                s.split("+").sumOf { it.trim().toIntOrNull() ?: 0 }
            }
            else -> s.toIntOrNull() ?: baseStock
        }
    }

    val isDuplicateBarcode = cleanBarcode.isNotBlank() && existingProducts.any {
        it.barcode.trim().equals(cleanBarcode, ignoreCase = true) &&
                (initialProduct == null || !cleanBarcode.equals(initialProduct.barcode.trim(), ignoreCase = true))
    }

    fun normalizeGramaje(g: String) = g.trim().replace("\\s+".toRegex(), "").lowercase()

    val isDuplicateNameAndGramaje = cleanName.isNotBlank() && existingProducts.any {
        it.barcode.trim() != (initialProduct?.barcode?.trim() ?: "") &&
                it.name.trim().equals(cleanName, ignoreCase = true) &&
                normalizeGramaje(it.gramaje) == normalizeGramaje(effectiveGramaje)
    }

    val hasSameNameDifferentGramaje = cleanName.isNotBlank() && !isDuplicateNameAndGramaje && existingProducts.any {
        it.barcode.trim() != (initialProduct?.barcode?.trim() ?: "") &&
                it.name.trim().equals(cleanName, ignoreCase = true)
    }

    val canSave = (canEditInfo || canEditStock) && cleanBarcode.isNotBlank() && cleanName.isNotBlank() && (isGramajeValid || !canEditInfo) && !isDuplicateBarcode && !isDuplicateNameAndGramaje && !isCostInvalid && parsedPrice > 0.0 && (parsedPrice > parsedCost)

    val performSave: () -> Unit = {
        if (canSave && !isSaving && parsedPrice > parsedCost) {
            onSaveProduct(
                Product(
                    barcode = cleanBarcode,
                    companyCode = companyCode.trim(),
                    name = cleanName,
                    gramaje = effectiveGramaje.trim(),
                    category = category,
                    unitPrice = parsedPrice,
                    costPrice = parsedCost,
                    currentStock = calculatedStock,
                    minStockAlert = minStock.toIntOrNull() ?: 5,
                    unitOfMeasure = if (selectedUnit == "Otro") customUnitText.ifBlank { "Unidad" } else selectedUnit
                )
            )
        }
    }

    Dialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(Modifier.padding(10.dp), contentAlignment = Alignment.Center) {
            val alturaDisponible = maxHeight
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = CardDark,
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderDark),
                modifier = Modifier
                    .widthIn(max = 640.dp).fillMaxWidth()
                    .heightIn(max = alturaDisponible)
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.key == Key.Enter && keyEvent.type == KeyEventType.KeyDown) {
                            if (canSave && !isSaving) {
                                performSave()
                                return@onPreviewKeyEvent true
                            }
                        }
                        false
                    }
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (initialProduct == null) "📦 Nuevo Producto al Catálogo" else "✏️ Editar Producto",
                            color = TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        IconButton(onClick = onDismiss, modifier = Modifier.size(24.dp)) {
                            Icon(imageVector = Icons.Default.Close, contentDescription = "Cerrar", tint = TextSecondary)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    val scrollFormulario = rememberScrollState()
                    Box(Modifier.weight(1f, fill = false).fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(end = 10.dp).verticalScroll(scrollFormulario)) {
                            if (!canEditInfo || !canEditStock) {
                                Surface(
                                    color = WarningYellow.copy(alpha = 0.15f),
                                    shape = RoundedCornerShape(8.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, WarningYellow),
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
                                ) {
                                    val msg = when {
                                        !canEditInfo && canEditStock -> "🔒 Modo Solo Stock: El Administrador deshabilitó editar datos/precios; solo puedes ajustar el stock."
                                        canEditInfo && !canEditStock -> "🔒 Stock Bloqueado: El Administrador deshabilitó modificar el stock."
                                        else -> "🔒 Solo Lectura: El Administrador restringió la edición de este producto."
                                    }
                                    Text(
                                        text = msg,
                                        color = WarningYellow,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(8.dp)
                                    )
                                }
                            }

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Column(Modifier.weight(1f).widthIn(min = 195.dp)) {
                                    // Código de Barras (Editable)
                                    OutlinedTextField(
                                        value = barcode,
                                        onValueChange = { if (canEditInfo) barcode = it },
                                        enabled = canEditInfo,
                                        label = { Text("Código de Barras", fontSize = 12.sp) },
                                        isError = isDuplicateBarcode,
                                        singleLine = true,
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedContainerColor = SurfaceDark,
                                            unfocusedContainerColor = SurfaceDark,
                                            focusedBorderColor = if (isDuplicateBarcode) AlertRed else AccentLime,
                                            unfocusedBorderColor = if (isDuplicateBarcode) AlertRed else BorderDark,
                                            errorBorderColor = AlertRed,
                                            focusedTextColor = TextPrimary,
                                            unfocusedTextColor = TextPrimary
                                        ),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    if (isDuplicateBarcode) {
                                        Text(
                                            text = "❌ Ya existe otro producto con este código de barras.",
                                            color = AlertRed,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                                        )
                                    }
                                }
                                Column(Modifier.weight(1f).widthIn(min = 195.dp)) {
                                    OutlinedTextField(
                                        value = companyCode,
                                        onValueChange = { companyCode = it },
                                        enabled = canEditInfo,
                                        label = { Text("Código de empresa (opcional)", fontSize = 12.sp) },
                                        singleLine = true,
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedContainerColor = SurfaceDark,
                                            unfocusedContainerColor = SurfaceDark,
                                            focusedBorderColor = AccentLime,
                                            unfocusedBorderColor = BorderDark,
                                            focusedTextColor = TextPrimary,
                                            unfocusedTextColor = TextPrimary
                                        ),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))

                            // Nombre del producto
                            OutlinedTextField(
                                value = name,
                                onValueChange = { if (canEditInfo) name = it },
                                enabled = canEditInfo,
                                label = { Text("Nombre del Producto", fontSize = 12.sp) },
                                isError = isDuplicateNameAndGramaje,
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = SurfaceDark,
                                    unfocusedContainerColor = SurfaceDark,
                                    focusedBorderColor = if (isDuplicateNameAndGramaje) AlertRed else AccentLime,
                                    unfocusedBorderColor = if (isDuplicateNameAndGramaje) AlertRed else BorderDark,
                                    errorBorderColor = AlertRed,
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary
                                ),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (isDuplicateNameAndGramaje) {
                                val duplicateMsg = if (effectiveGramaje.isNotBlank()) {
                                    "❌ Ya existe otro producto registrado con el mismo nombre y gramaje/volumen ($cleanName $effectiveGramaje)."
                                } else {
                                    "❌ Ya existe un producto con el nombre '$cleanName'. Ingresa el gramaje/volumen para diferenciarlo (ej: 500 ml, 2 L)."
                                }
                                Text(
                                    text = duplicateMsg,
                                    color = AlertRed,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                                )
                            } else if (hasSameNameDifferentGramaje) {
                                Text(
                                    text = "ℹ️ Se registrará como variante de presentación de '$cleanName' (${effectiveGramaje.ifBlank { "otra presentación" }}).",
                                    color = AccentLime,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Selección Dinámica de Gramaje / Volumen y Unidad de Medida
                            Text("Gramaje / Volumen & Unidad de Medida:", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = gramajeQty,
                                    onValueChange = { if (canEditInfo) gramajeQty = it },
                                    enabled = canEditInfo,
                                    label = { Text("Cantidad / Gramaje", fontSize = 11.sp) },
                                    placeholder = { Text("500, 1.5, 250", fontSize = 11.sp, color = TextMuted) },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = SurfaceDark,
                                        unfocusedContainerColor = SurfaceDark,
                                        focusedBorderColor = AccentLime,
                                        unfocusedBorderColor = BorderDark,
                                        focusedTextColor = TextPrimary,
                                        unfocusedTextColor = TextPrimary
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1.2f)
                                )

                                if (selectedUnit == "Otro") {
                                    OutlinedTextField(
                                        value = customUnitText,
                                        onValueChange = { if (canEditInfo) customUnitText = it },
                                        enabled = canEditInfo,
                                        label = { Text("Unidad", fontSize = 11.sp) },
                                        placeholder = { Text("pack, barra", fontSize = 11.sp, color = TextMuted) },
                                        singleLine = true,
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedContainerColor = SurfaceDark,
                                            unfocusedContainerColor = SurfaceDark,
                                            focusedBorderColor = AccentLime,
                                            unfocusedBorderColor = BorderDark,
                                            focusedTextColor = TextPrimary,
                                            unfocusedTextColor = TextPrimary
                                        ),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.weight(0.9f)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            // Chips para selector de unidades de medida
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                listOf("ml", "L", "g", "kg", "u", "Otro").forEach { unitOpt ->
                                    FilterChip(
                                        selected = selectedUnit == unitOpt,
                                        onClick = { if (canEditInfo) selectedUnit = unitOpt },
                                        enabled = canEditInfo,
                                        label = { Text(unitOpt, fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            containerColor = SurfaceDark,
                                            labelColor = TextSecondary,
                                            selectedContainerColor = AccentLime,
                                            selectedLabelColor = Color.Black
                                        ),
                                        shape = RoundedCornerShape(6.dp),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            if (effectiveGramaje.isNotBlank()) {
                                Text(
                                    text = "🏷️ Presentación resultante: $effectiveGramaje",
                                    color = AccentLime,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(start = 2.dp, top = 4.dp)
                                )
                            } else {
                                Text(
                                    text = "⚠️ Obligatorio: Ingresa la cantidad/gramaje o selecciona 'u' (Unidad).",
                                    color = AlertRed,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(start = 2.dp, top = 4.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Categoría fija (Dropdown / Selector)
                            Text("Categoría:", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf("Snack", "Bebidas", "Golosinas").forEach { cat ->
                                    FilterChip(
                                        selected = category.equals(cat, ignoreCase = true) || (cat == "Snack" && category.startsWith("Snack", ignoreCase = true)),
                                        onClick = { if (canEditInfo) category = cat },
                                        enabled = canEditInfo,
                                        label = { Text(cat, fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            containerColor = SurfaceDark,
                                            labelColor = TextSecondary,
                                            selectedContainerColor = AccentLime,
                                            selectedLabelColor = Color.Black
                                        ),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Precios
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedTextField(
                                    value = price,
                                    onValueChange = { if (canEditInfo) price = it },
                                    enabled = canEditInfo,
                                    label = { Text("Precio Venta (Bs)", fontSize = 11.sp) },
                                    isError = isCostInvalid,
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = SurfaceDark,
                                        unfocusedContainerColor = SurfaceDark,
                                        focusedBorderColor = if (isCostInvalid) AlertRed else AccentLime,
                                        unfocusedBorderColor = if (isCostInvalid) AlertRed else BorderDark,
                                        errorBorderColor = AlertRed,
                                        focusedTextColor = TextPrimary,
                                        unfocusedTextColor = TextPrimary
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1f)
                                )

                                OutlinedTextField(
                                    value = costPrice,
                                    onValueChange = { if (canEditInfo) costPrice = it },
                                    enabled = canEditInfo,
                                    label = { Text("Costo Compra (Bs)", fontSize = 11.sp) },
                                    isError = isCostInvalid,
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = SurfaceDark,
                                        unfocusedContainerColor = SurfaceDark,
                                        focusedBorderColor = if (isCostInvalid) AlertRed else AccentLime,
                                        unfocusedBorderColor = if (isCostInvalid) AlertRed else BorderDark,
                                        errorBorderColor = AlertRed,
                                        focusedTextColor = TextPrimary,
                                        unfocusedTextColor = TextPrimary
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (isCostInvalid) {
                                Text(
                                    text = "❌ El precio de venta ($parsedPrice Bs) debe ser mayor al costo de compra ($parsedCost Bs).",
                                    color = AlertRed,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Stock con soporte para Aumento Rápido (+X)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    OutlinedTextField(
                                        value = stockInput,
                                        onValueChange = { if (canEditStock) stockInput = it },
                                        enabled = canEditStock,
                                        label = { Text("Stock Actual (o +10)", fontSize = 11.sp) },
                                        placeholder = { Text("Ej: 40 o +10", fontSize = 11.sp, color = TextMuted) },
                                        singleLine = true,
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedContainerColor = SurfaceDark,
                                            unfocusedContainerColor = SurfaceDark,
                                            focusedBorderColor = AccentLime,
                                            unfocusedBorderColor = BorderDark,
                                            focusedTextColor = TextPrimary,
                                            unfocusedTextColor = TextPrimary
                                        ),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    )

                                    if (stockInput.trim().startsWith("+") || stockInput.trim().contains("+")) {
                                        Text(
                                            text = "⚡ Stock resultante: $calculatedStock u.",
                                            color = AccentLime,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(start = 2.dp, top = 2.dp)
                                        )
                                    }
                                }

                                OutlinedTextField(
                                    value = minStock,
                                    onValueChange = { if (canEditStock) minStock = it },
                                    enabled = canEditStock,
                                    label = { Text("Alerta Stock Mínimo", fontSize = 11.sp) },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = SurfaceDark,
                                        unfocusedContainerColor = SurfaceDark,
                                        focusedBorderColor = AccentLime,
                                        unfocusedBorderColor = BorderDark,
                                        focusedTextColor = TextPrimary,
                                        unfocusedTextColor = TextPrimary
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            // Botones rápidos para sumar stock
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Suma rápida:", color = TextMuted, fontSize = 10.sp)
                                listOf(5, 10, 20, 50).forEach { delta ->
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = SurfaceDark,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, BorderDark)
                                    ) {
                                        TextButton(
                                            onClick = {
                                                if (canEditStock) {
                                                    val currentNum = stockInput.removePrefix("+").toIntOrNull() ?: baseStock
                                                    stockInput = (currentNum + delta).toString()
                                                }
                                            },
                                            enabled = canEditStock,
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                            modifier = Modifier.height(24.dp)
                                        ) {
                                            Text("+$delta", color = AccentLime, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                        VerticalScrollbar(
                            modifier = Modifier.align(Alignment.CenterEnd).matchParentSize().wrapContentWidth(Alignment.End),
                            adapter = rememberScrollbarAdapter(scrollFormulario),
                            style = defaultScrollbarStyle().copy(
                                unhoverColor = TextSecondary.copy(alpha = 0.60f),
                                hoverColor = AccentLime
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Botones Guardar / Eliminar
                    if (!saveError.isNullOrBlank()) {
                        Text(saveError, color = AlertRed, fontSize = 12.sp)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (canDelete) {
                            Button(
                                onClick = { onDeleteProduct(initialProduct!!.barcode) },
                                enabled = !isSaving,
                                colors = ButtonDefaults.buttonColors(containerColor = AlertRed, contentColor = Color.White),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Icon(imageVector = Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Eliminar", fontSize = 12.sp)
                            }
                        } else {
                            Spacer(modifier = Modifier.width(10.dp))
                        }

                        Button(
                            onClick = performSave,
                            enabled = canSave && !isSaving,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AccentLime,
                                contentColor = Color.Black,
                                disabledContainerColor = SurfaceDark,
                                disabledContentColor = TextMuted
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            if (isSaving) {
                                CircularProgressIndicator(color = Color.Black, modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Guardando...", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            } else {
                                Icon(imageVector = Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Guardar", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}
