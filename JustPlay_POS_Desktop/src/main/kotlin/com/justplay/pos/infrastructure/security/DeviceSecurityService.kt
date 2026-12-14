package com.justplay.pos.infrastructure.security

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import com.justplay.pos.services.AutoUpdaterService
import com.justplay.pos.ui.state.WorkerPermissions

data class DeviceIdentity(
    val deviceId: String,
    val hardwareUuid: String,
    var pcName: String,
    val hostname: String,
    val osName: String,
    var sessionToken: String,
    var isAuthorized: Boolean = true
)

data class OperadorPOS(val id: String, val nombre: String, val vetado: Boolean, val motivo: String)

class UpgradeRequiredException(message: String) : RuntimeException(message)
class UnauthorizedException(message: String) : RuntimeException(message)

/**
 * Servicio de Seguridad, Identidad de Hardware, Control de Versión (Force Update)
 * y Heartbeat en tiempo real para JustPlay POS Desktop.
 */
class DeviceSecurityService(
    private var baseUrl: String = "https://justplay-a081e-default-rtdb.firebaseio.com",
    private val appVersion: String = AutoUpdaterService.CURRENT_APP_VERSION,
    private val configDir: File = File(System.getProperty("user.home"), ".justplay_pos"),
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val identityFile = File(configDir, "device_identity.json")
    val identity: DeviceIdentity
    private val _operador = MutableStateFlow<OperadorPOS?>(null)
    val operador: StateFlow<OperadorPOS?> = _operador.asStateFlow()

    fun auditActor(): String = _operador.value?.nombre ?: identity.pcName

    suspend fun seleccionarOperador(id: String) {
        val identificador = id.trim().lowercase(Locale.ROOT)
        require(identificador.matches(Regex("[0-9a-f]{8}"))) { "Ingresa el ID de ocho caracteres que aparece en Employ o Admin." }
        _operador.value = consultarOperador(identificador)
    }

    private suspend fun consultarOperador(id: String): OperadorPOS = coroutineScope {
        val nombre = async(Dispatchers.IO) { leerCampoPersonal(id, "nombre")?.asString.orEmpty() }
        val app = async(Dispatchers.IO) { leerCampoPersonal(id, "app")?.asString.orEmpty() }
        val vetado = async(Dispatchers.IO) { leerCampoPersonal(id, "bloqueado")?.asBoolean == true }
        val registrado = nombre.await()
        check(app.await().contains("Employ", ignoreCase = true) && registrado.isNotBlank()) {
            "Ese ID no corresponde a un empleado registrado."
        }
        val bloqueado = vetado.await()
        val motivo = if (bloqueado) withContext(Dispatchers.IO) {
            leerCampoPersonal(id, "motivoBloqueo")?.asString.orEmpty()
        } else ""
        OperadorPOS(id, registrado, bloqueado, motivo)
    }

    private fun leerCampoPersonal(id: String, campo: String): com.google.gson.JsonPrimitive? {
        val request = Request.Builder().url("$baseUrl/presencia_usuarios/$id/$campo.json").get().build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw java.io.IOException("No se pudo verificar el empleado (${response.code}).")
            val value = gson.fromJson(response.body?.string(), com.google.gson.JsonElement::class.java)
            value?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
        }
    }

    private val _isDeviceRevokedFlow = MutableStateFlow(false)
    val isDeviceRevokedFlow: StateFlow<Boolean> = _isDeviceRevokedFlow.asStateFlow()

    private val _isVersionObsoleteFlow = MutableStateFlow(false)
    val isVersionObsoleteFlow: StateFlow<Boolean> = _isVersionObsoleteFlow.asStateFlow()

    private val _minRequiredVersionFlow = MutableStateFlow("1.0.0")
    val minRequiredVersionFlow: StateFlow<String> = _minRequiredVersionFlow.asStateFlow()

    private val _workerPermissionsFlow = MutableStateFlow(
        WorkerPermissions(crearProducto = false, editarProducto = false, eliminarProducto = false, ajustarStock = false)
    )
    val workerPermissionsFlow: StateFlow<WorkerPermissions> = _workerPermissionsFlow.asStateFlow()
    private val revisionPermisos = Mutex()
    @Volatile
    var ventasPermitidas: Boolean = true
        private set

    private var heartbeatJob: Job? = null

    init {
        if (!configDir.exists()) {
            configDir.mkdirs()
        }
        identity = loadOrCreateIdentity()

        scope.launch {
            operador.map { it?.id }.distinctUntilChanged().collectLatest { id ->
                if (id == null) return@collectLatest
                while (isActive) {
                    delay(5_000)
                    try {
                        val actual = leerCampoPersonal(id, "bloqueado")?.asBoolean == true
                        val previo = _operador.value
                        if (previo?.id == id && previo.vetado != actual) {
                            // Recheck the identity when the flag changes or its profile disappears.
                            val actualizado = try {
                                consultarOperador(id)
                            } catch (_: IllegalStateException) {
                                previo.copy(vetado = true, motivo = "El operador ya no está registrado.")
                            }
                            _operador.update { if (it?.id == id) actualizado else it }
                        }
                    } catch (_: java.io.IOException) {
                        // Keep the last verified status until connectivity returns.
                    }
                }
            }
        }

        // Shutdown hook para marcar OFFLINE al salir
        Runtime.getRuntime().addShutdownHook(Thread {
            try {
                sendOfflineStatusSync()
            } catch (_: Exception) {}
        })
    }

    private fun loadOrCreateIdentity(): DeviceIdentity {
        if (identityFile.exists()) {
            try {
                val json = identityFile.readText()
                val id = gson.fromJson(json, DeviceIdentity::class.java)
                if (id != null && id.deviceId.isNotBlank()) {
                    return id
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        // Generar nueva identidad de hardware
        val hostname = try { InetAddress.getLocalHost().hostName } catch (_: Exception) { "PC-UNKNOWN" }
        val os = "${System.getProperty("os.name")} ${System.getProperty("os.arch")}"
        val hwFingerprint = generateHardwareFingerprint(hostname, os)
        val shortId = "POS-PC-" + hwFingerprint.take(8).uppercase(Locale.ROOT)
        val initialToken = "TOK_${UUID.randomUUID().toString().replace("-", "").take(16)}"

        val newIdentity = DeviceIdentity(
            deviceId = shortId,
            hardwareUuid = hwFingerprint,
            pcName = "Caja $hostname",
            hostname = hostname,
            osName = os,
            sessionToken = initialToken,
            isAuthorized = true
        )

        saveIdentity(newIdentity)
        return newIdentity
    }

    fun saveIdentity(id: DeviceIdentity) {
        try {
            identityFile.writeText(gson.toJson(id))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun generateHardwareFingerprint(hostname: String, os: String): String {
        return try {
            val user = System.getProperty("user.name") ?: "user"
            val sb = StringBuilder("$hostname|$os|$user")
            
            // Intentar obtener MAC Address de interfaces de red
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                val mac = ni.hardwareAddress
                if (mac != null && mac.isNotEmpty()) {
                    sb.append("|").append(mac.joinToString(":") { "%02X".format(it) })
                    break
                }
            }

            val md = MessageDigest.getInstance("SHA-256")
            val hash = md.digest(sb.toString().toByteArray())
            hash.joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            UUID.randomUUID().toString()
        }
    }

    /**
     * Inicia el latido (Heartbeat / Ping) periódico cada 30 segundos.
     */
    fun startHeartbeat() {
        if (heartbeatJob != null && heartbeatJob?.isActive == true) return

        heartbeatJob = scope.launch {
            while (isActive) {
                try {
                    sendHeartbeat()
                    checkMinVersion()
                } catch (e: Exception) {
                    // Fallo de red temporal
                }
                delay(30000) // 30 segundos
            }
        }
    }

    fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    suspend fun refreshSecurityStatus() = withContext(Dispatchers.IO) {
        try {
            sendHeartbeat()
            checkMinVersion()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private suspend fun sendHeartbeat() = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val nowStr = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault()).format(Date(now))
        val ip = try { InetAddress.getLocalHost().hostAddress } catch (_: Exception) { "127.0.0.1" }

        val payload = mapOf(
            "deviceId" to identity.deviceId,
            "hardwareUuid" to identity.hardwareUuid,
            "hostname" to identity.hostname,
            "osName" to identity.osName,
            "appVersion" to appVersion,
            "ipAddress" to ip,
            "lastHeartbeat" to now,
            "lastHeartbeatStr" to nowStr,
            "enLineaPos" to true
        )

        val jsonBody = gson.toJson(payload).toRequestBody(jsonMediaType)
        val request = Request.Builder()
            .url("$baseUrl/terminales_pos/${identity.deviceId}.json")
            .patch(jsonBody)
            .build()

        try {
            client.newCall(request).execute().close()
        } catch (_: java.io.IOException) {
            // Una escritura de presencia fallida no impide consultar los permisos.
        }
        revisionPermisos.withLock { verifyTerminalAuthorization() }
    }

    suspend fun permisosInventarioActuales(): WorkerPermissions? = revisionPermisos.withLock {
        if (!verifyTerminalAuthorization()) return@withLock null
        validateAuthGuard("/productos_catalogo")
        workerPermissionsFlow.value
    }

    suspend fun verifyInventoryPermission(allowed: (WorkerPermissions) -> Boolean): Boolean {
        return permisosInventarioActuales()?.let(allowed) == true
    }

    private suspend fun verifyTerminalAuthorization(): Boolean = withContext(Dispatchers.IO) {
        try {
            // 1. Obtener configuración global de config_pos
            val globalReq = Request.Builder()
                .url("$baseUrl/config_pos.json")
                .get()
                .build()

            var posHabilitadoGlobal = true
            var permitirTodasLasPc = true
            var permisosGlobales = WorkerPermissions()

            client.newCall(globalReq).execute().use { gResp ->
                if (!gResp.isSuccessful) return@withContext false
                run {
                    val gBody = gResp.body?.string()?.trim()
                    if (gBody != null && gBody != "null") {
                        val mapType = object : TypeToken<Map<String, Any?>>() {}.type
                        val configMap: Map<String, Any?> = gson.fromJson(gBody, mapType) ?: emptyMap()
                        posHabilitadoGlobal = configMap["habilitado"] as? Boolean
                            ?: configMap["pos_habilitado"] as? Boolean ?: true
                        permitirTodasLasPc = configMap["permitir_todas_las_pc"] as? Boolean ?: true

                        @Suppress("UNCHECKED_CAST")
                        val permsMap = configMap["permisos_trabajadores"] as? Map<String, Any?>
                        if (permsMap != null) {
                            permisosGlobales = WorkerPermissions(
                                crearProducto = permsMap["crear_producto"] as? Boolean ?: true,
                                editarProducto = permsMap["editar_producto"] as? Boolean ?: true,
                                eliminarProducto = permsMap["eliminar_producto"] as? Boolean ?: true,
                                ajustarStock = permsMap["ajustar_stock"] as? Boolean ?: true,
                                eliminarRegistroHoy = permsMap["eliminar_registro_hoy"] as? Boolean ?: true
                            )
                        }
                    }
                }
            }

            if (!posHabilitadoGlobal) {
                _isDeviceRevokedFlow.value = true
                ventasPermitidas = false
                return@withContext false
            }

            // 2. Verificar autorización de esta terminal individual
            val request = Request.Builder()
                .url("$baseUrl/terminales_pos/${identity.deviceId}.json")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext false
                run {
                    val body = response.body?.string()
                    if (body != null && body != "null") {
                        val mapType = object : TypeToken<Map<String, Any?>>() {}.type
                        val data: Map<String, Any?> = gson.fromJson(body, mapType) ?: emptyMap()

                        val remoteName = (data["nombre"] as? String)?.takeIf { it.isNotBlank() }
                        if (remoteName != null && remoteName != identity.pcName) {
                            identity.pcName = remoteName
                            saveIdentity(identity)
                        }
                        val auth = data["autorizado"] as? Boolean ?: true
                        val ventasHabilitadas = data["ventasHabilitadas"] as? Boolean ?: auth
                        val estado = data["estadoConexion"] as? String ?: "ONLINE"
                        val remoteToken = data["sessionToken"] as? String ?: ""

                        val accesoValido = auth && estado != "DESVINCULADO" &&
                            (remoteToken.isBlank() || remoteToken == identity.sessionToken)
                        ventasPermitidas = accesoValido && (permitirTodasLasPc || ventasHabilitadas)
                        val inventario = accesoValido && data["inventarioHabilitado"] == true
                        _workerPermissionsFlow.value = permisosGlobales.copy(
                            crearProducto = inventario && permisosGlobales.crearProducto,
                            editarProducto = inventario && permisosGlobales.editarProducto,
                            eliminarProducto = inventario && permisosGlobales.eliminarProducto,
                            ajustarStock = inventario && permisosGlobales.ajustarStock
                        )

                        if (!accesoValido) {
                            _isDeviceRevokedFlow.value = true
                            identity.isAuthorized = false
                            saveIdentity(identity)
                        } else {
                            _isDeviceRevokedFlow.value = false
                            identity.isAuthorized = true
                            if (remoteToken.isNotBlank() && identity.sessionToken != remoteToken) {
                                identity.sessionToken = remoteToken
                                saveIdentity(identity)
                            }
                        }
                        return@withContext accesoValido
                    } else {
                        ventasPermitidas = false
                        _workerPermissionsFlow.value = permisosGlobales.copy(
                            crearProducto = false, editarProducto = false, eliminarProducto = false, ajustarStock = false
                        )
                        return@withContext false
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private suspend fun checkMinVersion() = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("$baseUrl/config_pos/min_app_version_desktop.json")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val minVer = response.body?.string()?.replace("\"", "")?.trim() ?: "1.0.0"
                    _minRequiredVersionFlow.value = minVer
                    val isObsolete = compareVersions(appVersion, minVer) < 0
                    _isVersionObsoleteFlow.value = isObsolete
                }
            }
        } catch (_: Exception) {}
    }

    private fun sendOfflineStatusSync() {
        try {
            val payload = mapOf("enLineaPos" to false)
            val jsonBody = gson.toJson(payload).toRequestBody(jsonMediaType)
            val request = Request.Builder()
                .url("$baseUrl/terminales_pos/${identity.deviceId}.json")
                .patch(jsonBody)
                .build()
            client.newCall(request).execute().close()
        } catch (_: Exception) {}
    }

    /**
     * AuthGuard: Valida que el cliente tenga una versión compatible (426)
     * y un token de dispositivo autorizado (401).
     */
    fun validateAuthGuard(endpoint: String = "") {
        if (_operador.value?.vetado == true) {
            throw UnauthorizedException("Operador vetado. Selecciona otro operador autorizado.")
        }
        if (_isVersionObsoleteFlow.value) {
            throw UpgradeRequiredException("HTTP 426 Upgrade Required: Tu versión de JustPlay POS (v$appVersion) está obsoleta. Es obligatorio actualizar a v${_minRequiredVersionFlow.value}.")
        }
        if (_isDeviceRevokedFlow.value || !identity.isAuthorized) {
            throw UnauthorizedException("HTTP 401 Unauthorized: Esta terminal POS (${identity.deviceId}) ha sido desvinculada o no está autorizada por el Administrador.")
        }
    }

    fun reauthorizeLocally(newToken: String) {
        identity.sessionToken = newToken
        identity.isAuthorized = true
        _isDeviceRevokedFlow.value = false
        saveIdentity(identity)
        scope.launch { sendHeartbeat() }
    }

    companion object {
        /**
         * Comparador semántico de versiones (e.g. "1.0.1" vs "1.1.0").
         * Retorna < 0 si v1 < v2, 0 si v1 == v2, > 0 si v1 > v2.
         */
        fun compareVersions(v1: String, v2: String): Int {
            val parts1 = v1.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
            val parts2 = v2.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
            val maxLen = maxOf(parts1.size, parts2.size)

            for (i in 0 until maxLen) {
                val p1 = parts1.getOrElse(i) { 0 }
                val p2 = parts2.getOrElse(i) { 0 }
                if (p1 != p2) {
                    return p1.compareTo(p2)
                }
            }
            return 0
        }
    }
}
