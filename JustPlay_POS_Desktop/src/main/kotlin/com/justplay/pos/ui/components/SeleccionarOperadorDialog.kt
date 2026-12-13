package com.justplay.pos.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun SeleccionarOperadorDialog(
    operadorActual: String,
    onSeleccion: suspend (String) -> Unit,
    onGuardado: () -> Unit,
    onCerrar: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var id by remember { mutableStateOf(operadorActual) }
    var error by remember { mutableStateOf<String?>(null) }
    var verificando by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!verificando) onCerrar() },
        title = { Text("Operador de caja") },
        text = {
            OutlinedTextField(
                value = id,
                onValueChange = { id = it
                    error = null },
                singleLine = true,
                enabled = !verificando,
                isError = error != null,
                label = { Text("ID del empleado") },
                supportingText = { Text(error ?: "El ID aparece en Employ y en Admin → Personal móvil.") }
            )
        },
        confirmButton = {
            TextButton(
                enabled = id.isNotBlank() && !verificando,
                onClick = {
                    verificando = true
                    scope.launch {
                        try {
                            onSeleccion(id)
                            onGuardado()
                        } catch (cancelado: CancellationException) {
                            throw cancelado
                        } catch (fallo: Exception) {
                            error = fallo.message ?: "No se pudo verificar el empleado."
                        } finally {
                            verificando = false
                        }
                    }
                }
            ) { Text(if (verificando) "Verificando…" else "Seleccionar") }
        },
        dismissButton = { TextButton(enabled = !verificando, onClick = onCerrar) { Text("Cerrar") } }
    )
}
