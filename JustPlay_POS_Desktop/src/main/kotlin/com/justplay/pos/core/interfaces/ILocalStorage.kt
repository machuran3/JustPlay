package com.justplay.pos.core.interfaces

import com.justplay.pos.core.models.Product
import com.justplay.pos.core.models.SaleTransaction

data class PendingCatalogItem(
    val barcode: String,
    val action: String, // "UPSERT" or "DELETE"
    val productJson: String,
    val timestamp: String
)

/**
 * Liskov Substitution: Abstracción de persistencia local en disco para modo offline y auditoría.
 */
interface ILocalStorage {
    suspend fun initialize()
    suspend fun saveSale(sale: SaleTransaction)
    suspend fun getUnsyncedSales(): List<SaleTransaction>
    suspend fun markSaleAsSynced(saleId: String)
    suspend fun getAllSales(limit: Int = 100): List<SaleTransaction>
    suspend fun cacheProducts(products: List<Product>, replace: Boolean = false)
    suspend fun getCachedProducts(): List<Product>
    suspend fun queuePendingCatalogSync(barcode: String, action: String, product: Product?)
    suspend fun getPendingCatalogSync(): List<PendingCatalogItem>
    suspend fun removePendingCatalogSync(barcode: String)
}
