package com.example.adminjustplay

data class ProductoItem(
    val barcode: String = "",
    val nombre: String = "",
    val precio: Double = 0.0,
    val stock: Int = 0,
    val gramaje: String = ""
) {
    val etiqueta: String get() = if (gramaje.isBlank()) nombre else "$nombre · $gramaje"
}
