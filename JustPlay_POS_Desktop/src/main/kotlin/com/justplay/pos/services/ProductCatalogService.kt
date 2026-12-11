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
        
        // Si no hay productos locales, sembramos un catálogo inicial de ejemplo
        if (_productsFlow.value.isEmpty()) {
            seedInitialDemoProducts()
        }

        // Intentar sincronizar catálogo con Firebase en segundo plano
        scope.launch {
            syncWithCloud()
        }
    }

    private suspend fun loadLocalProducts() {
        val cached = localStorage.getCachedProducts()
        _productsFlow.value = cached
    }

    suspend fun syncWithCloud() {
        val cloudProducts = cloudSyncService.fetchCatalogFromCloud()
        if (!cloudProducts.isNullOrEmpty()) {
            localStorage.cacheProducts(cloudProducts)
            _productsFlow.value = cloudProducts
        }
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

    fun saveOrUpdateProduct(product: Product, oldBarcode: String? = null, includeStock: Boolean = true) {
        // Validación: Precios no negativos y precio de venta estrictamente mayor al costo de compra
        require(product.unitPrice >= 0.0 && product.costPrice >= 0.0) {
            "El precio de venta (${product.unitPrice}) y el costo de compra (${product.costPrice}) deben ser mayores o iguales a cero."
        }
        require(product.unitPrice > product.costPrice) {
            "El precio de venta (${product.unitPrice} Bs) debe ser mayor al costo de compra (${product.costPrice} Bs)."
        }

        val now = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        val actual = _productsFlow.value.firstOrNull { it.barcode == product.barcode }
        val updated = product.copy(
            lastUpdated = now,
            currentStock = if (includeStock) product.currentStock else actual?.currentStock ?: product.currentStock
        )
        val currentList = _productsFlow.value.toMutableList()

        if (oldBarcode != null && oldBarcode.isNotBlank() && oldBarcode != updated.barcode) {
            currentList.removeAll { it.barcode == oldBarcode }
        }

        val index = currentList.indexOfFirst { it.barcode == updated.barcode }
        if (index >= 0) {
            currentList[index] = updated
        } else {
            currentList.add(updated)
        }

        _productsFlow.value = currentList
        scope.launch {
            catalogSyncMutex.withLock {
                val pendiente = localStorage.getPendingCatalogSync().find { it.barcode == updated.barcode }
                val stockPendiente = if (!includeStock && pendiente?.action == "UPSERT_STOCK") {
                    com.google.gson.Gson().fromJson(pendiente.productJson, Product::class.java)?.currentStock
                } else null
                val incluirStock = includeStock || stockPendiente != null
                val paraGuardar = if (stockPendiente == null) updated else updated.copy(currentStock = stockPendiente)
                localStorage.cacheProducts(listOf(paraGuardar))
                localStorage.queuePendingCatalogSync(
                    updated.barcode, if (incluirStock) "UPSERT_STOCK" else "UPSERT_METADATA", paraGuardar
                )
                if (oldBarcode != null && oldBarcode.isNotBlank() && oldBarcode != updated.barcode) {
                    // A successful upsert must precede removing the old code.
                    if (!cloudSyncService.pushProductToCloud(paraGuardar, incluirStock)) return@withLock
                    localStorage.removePendingCatalogSync(updated.barcode)
                    localStorage.queuePendingCatalogSync(oldBarcode, "DELETE", null)
                }
                enviarCatalogoPendiente()
            }
        }
    }

    suspend fun syncPendingCatalogWithCloud() {
        catalogSyncMutex.withLock {
            enviarCatalogoPendiente()
            syncWithCloud()
        }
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
        saveOrUpdateProduct(product, null)
    }

    override suspend fun updateStock(barcode: String, quantitySold: Int) {
        val current = getProductByBarcode(barcode) ?: return
        guardarStockLocal(barcode, maxOf(0, current.currentStock - quantitySold))
    }

    suspend fun syncStockMovement(barcode: String, quantitySold: Int, movementId: String): Boolean {
        val stock = cloudSyncService.adjustInventory(barcode, quantitySold, movementId) ?: return false
        guardarStockLocal(barcode, stock)
        return true
    }

    suspend fun syncStockMovements(amounts: Map<String, Int>, movementId: String): Boolean {
        val stocks = cloudSyncService.adjustStock(amounts, movementId) ?: return false
        for ((barcode, stock) in stocks) guardarStockLocal(barcode, stock)
        return true
    }

    private suspend fun guardarStockLocal(barcode: String, stock: Int) {
        val current = getProductByBarcode(barcode) ?: return
        val updated = current.copy(currentStock = stock)
        _productsFlow.value = _productsFlow.value.map { if (it.barcode == barcode) updated else it }
        localStorage.cacheProducts(listOf(updated))
    }

    override suspend fun deleteProduct(barcode: String) {
        val currentList = _productsFlow.value.toMutableList()
        currentList.removeAll { it.barcode == barcode }
        _productsFlow.value = currentList

        catalogSyncMutex.withLock {
            localStorage.queuePendingCatalogSync(barcode, "DELETE", null)
            enviarCatalogoPendiente()
        }
    }

    private suspend fun seedInitialDemoProducts() {
        val now = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        val demoList = listOf(
            Product("77510001", "Coca Cola 500ml", "Bebidas", 8.0, 5.0, 50, 5, true, "Unidad", now),
            Product("77510002", "Sprite 500ml", "Bebidas", 8.0, 5.0, 35, 5, true, "Unidad", now),
            Product("77510003", "Agua Mineral 500ml", "Bebidas", 5.0, 3.0, 40, 5, true, "Unidad", now),
            Product("77520001", "Pipocas / Palomitas Grandes", "Snacks", 15.0, 4.0, 100, 10, true, "Porción", now),
            Product("77520002", "Pipocas / Palomitas Medianas", "Snacks", 10.0, 3.0, 100, 10, true, "Porción", now),
            Product("77520003", "Nachos con Queso", "Snacks", 18.0, 8.0, 25, 5, true, "Porción", now),
            Product("77530001", "Doritos 110g", "Golosinas", 12.0, 8.0, 30, 5, true, "Bolsa", now),
            Product("77530002", "Pringles Original", "Golosinas", 20.0, 14.0, 20, 3, true, "Tubo", now),
            Product("77530003", "Chocolatinas / M&M", "Golosinas", 10.0, 6.5, 45, 5, true, "Unidad", now)
        )
        localStorage.cacheProducts(demoList)
        _productsFlow.value = demoList
    }
}
