package com.example.minicine01

internal fun parsearDuracionSalaEnSegundos(texto: String): Long? {
    val partes = texto.split(':')
    if (partes.size > 3 || partes.any { parte ->
            parte.isEmpty() || parte.any { it !in '0'..'9' }
        }) return null

    val primero = partes[0].toIntOrNull() ?: return null
    if (partes.size == 1) return (primero * 60L).takeIf { it > 0 }

    val minutos = partes[1].toIntOrNull() ?: return null
    val segundos = if (partes.size == 3) partes[2].toIntOrNull() ?: return null else 0
    if (minutos > 59 || segundos > 59) return null

    val total = primero * 3600L + minutos * 60L + segundos
    return total.takeIf { it > 0 && it / 60 <= Int.MAX_VALUE }
}
