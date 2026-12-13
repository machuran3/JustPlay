package com.justplay.pos.services

import com.justplay.pos.core.interfaces.ICloudSyncService
import com.justplay.pos.core.interfaces.ILocalStorage
import com.justplay.pos.core.interfaces.IProductRepository
import com.justplay.pos.core.models.Product
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ProductCatalogService(
    private val localStorage: ILocalStorage,
    private val cloudSyncService: ICloudSyncService,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default)
) : IProductRepository {

    private val catalogSyncMutex = Mutex()
    private val _productsFlow = MutableStateFlow<List<Product>>(emptyList())
    val productsFlow: StateFlow<List<Product>> = _productsFlow.asStateFlow()

    suspend fun initialize() {
        localStorage.initialize()
        loadLocalProducts()

        // Intentar sincronizar catálogo con Firebase en segundo plano
        scope.launch {
            syncWithCloud()
        }
    }

    private suspend fun loadLocalProducts() {
        val cached = localStorage.getCachedProducts()
        _productsFlow.value = cached
    }

    suspend fun syncWithCloud(): Boolean = catalogSyncMutex.withLock {
        cargarCatalogoRemoto()
    }

    private suspend fun cargarCatalogoRemoto(): Boolean {
        val productos = cloudSyncService.fetchCatalogFromCloud() ?: return false
        val catalogo = productos.filter { it.active }
        localStorage.cacheProducts(catalogo, replace = true)
        _productsFlow.value = catalogo
        return true
    }

    override suspend fun getProductByBarcode(barcode: String): Product? {
        val clean = barcode.trim()
        return _productsFlow.value.find { it.barcode.equals(clean, ignoreCase = true) }
    }

    override suspend fun getAllProducts(): List<Product> {
        return _productsFlow.value
    }

    override suspend fun searchProducts(query: String): List<Product> {
        val clean = query.trim().lowercase()
        if (clean.isEmpty()) return _productsFlow.value
        return _productsFlow.value.filter {
            it.name.lowercase().contains(clean) ||
            it.barcode.contains(clean) ||
            it.category.lowercase().contains(clean)
        }
    }

    suspend fun guardarProducto(
        producto: Product, original: Product?, incluirStock: Boolean
    ): Boolean = catalogSyncMutex.withLock {
        require(producto.unitPrice.isFinite() && producto.costPrice.isFinite() &&
            producto.costPrice >= 0 && producto.unitPrice > producto.costPrice) {
            "El precio de venta debe ser mayor al costo y ambos deben ser válidos."
        }
        require(producto.currentStock >= 0) { "El stock no puede ser negativo." }
        val ahora = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        val actualizado = producto.copy(lastUpdated = ahora)
        val guardado = if (original != null && original.barcode != producto.barcode) {
            cloudSyncService.renameProductInCloud(original, actualizado, incluirStock)
        } else {
            cloudSyncService.pushProductToCloud(
                actualizado,
                includeStock = incluirStock,
                expectedStock = original?.currentStock?.takeIf { incluirStock }
            )
        }
        if (guardado) {
            localStorage.removePendingCatalogSync(producto.barcode)
            if (original != null && original.barcode != producto.barcode) {
                localStorage.removePendingCatalogSync(original.barcode)
            }
            cargarCatalogoRemoto()
        }
        guardado
    }

    suspend fun syncPendingCatalogWithCloud(): Boolean = catalogSyncMutex.withLock {
        enviarCatalogoPendiente()
        cargarCatalogoRemoto()
    }

    private suspend fun enviarCatalogoPendiente() {
        val gson = com.google.gson.Gson()
        for (item in localStorage.getPendingCatalogSync()) {
            val ok = when {
                item.action == "DELETE" -> cloudSyncService.deleteProductFromCloud(item.barcode)
                item.action.startsWith("UPSERT") && item.productJson.isNotBlank() -> {
                    val producto = gson.fromJson(item.productJson, Product::class.java)
                    cloudSyncService.pushProductToCloud(producto, includeStock = item.action == "UPSERT_STOCK")
                }
                else -> false
            }
            if (ok) localStorage.removePendingCatalogSync(item.barcode)
        }
    }

    override suspend fun saveOrUpdateProduct(product: Product) {
        val original = getProductByBarcode(product.barcode)
        check(guardarProducto(product, original, incluirStock = true)) { "No se pudo confirmar el inventario." }
    }

    override suspend fun updateStock(barcode: String, quantitySold: Int) {
        catalogSyncMutex.withLock {
            val current = getProductByBarcode(barcode) ?: return@withLock
            guardarStockLocal(barcode, maxOf(0, current.currentStock - quantitySold))
        }
    }

    suspend fun syncStockMovement(barcode: String, quantitySold: Int, movementId: String): Boolean {
        val stock = cloudSyncService.adjustInventory(barcode, quantitySold, movementId) ?: return false
        catalogSyncMutex.withLock { guardarStockLocal(barcode, stock) }
        return true
    }

    suspend fun syncStockMovements(amounts: Map<String, Int>, movementId: String): Boolean {
        val stocks = cloudSyncService.adjustStock(amounts, movementId) ?: return false
        catalogSyncMutex.withLock {
            for ((barcode, stock) in stocks) guardarStockLocal(barcode, stock)
        }
        return true
    }

    private suspend fun guardarStockLocal(barcode: String, stock: Int) {
        val current = getProductByBarcode(barcode) ?: return
        val updated = current.copy(currentStock = stock)
        _productsFlow.value = _productsFlow.value.map { if (it.barcode == barcode) updated else it }
        localStorage.cacheProducts(listOf(updated))
    }

    override suspend fun deleteProduct(barcode: String) {
        check(eliminarProducto(barcode)) { "No se pudo confirmar la eliminación del producto." }
    }

    suspend fun eliminarProducto(barcode: String): Boolean = catalogSyncMutex.withLock {
        if (!cloudSyncService.deleteProductFromCloud(barcode)) return@withLock false
        localStorage.removePendingCatalogSync(barcode)
        if (!cargarCatalogoRemoto()) {
            val catalogo = _productsFlow.value.filterNot { it.barcode == barcode }
            localStorage.cacheProducts(catalogo, replace = true)
            _productsFlow.value = catalogo
        }
        true
    }
}
