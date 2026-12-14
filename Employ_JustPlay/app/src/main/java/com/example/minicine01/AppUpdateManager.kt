package com.example.minicine01

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object AppUpdateManager {

    data class ActualizacionInfo(
        val hayNuevaVersion: Boolean,
        val versionActual: String,
        val versionNueva: String,
        val novedades: String,
        val urlDescargaApk: String,
        val esObligatoria: Boolean = false
    )

    private var dialogoActual: AlertDialog? = null

    /**
     * Comprueba si hay una nueva versión disponible consultando Firebase Realtime Database
     * o la API de GitHub Releases.
     */
    fun verificarActualizacion(
        activity: Activity,
        nombreApp: String = "Employ_JustPlay",
        githubOwnerRepo: String? = "machuran3/JustPlay",
        mostrarToastSiNoHay: Boolean = false,
        forzarObligatoria: Boolean = false
    ) {
        val versionActual = obtenerVersionAppActual(activity)

        // Si se fuerza actualización obligatoria (por versión mínima obsoleta), consultar directamente GitHub Releases
        if (forzarObligatoria && !githubOwnerRepo.isNullOrEmpty()) {
            consultarGitHubReleases(
                activity = activity,
                githubOwnerRepo = githubOwnerRepo,
                versionActual = versionActual,
                mostrarToastSiNoHay = mostrarToastSiNoHay,
                forzarObligatoria = true,
                versionMinimaRequerida = "Actualización Requerida",
                esObligatoriaDb = true
            )
            return
        }

        // 1. Consultar primero la configuración de versión mínima global (Desktop y Celular)
        val configPosRef = FirebaseDatabase.getInstance().getReference("config_pos")
        configPosRef.addListenerForSingleValueEvent(object : ValueEventListener {
            override fun onDataChange(posSnap: DataSnapshot) {
                val minVerPos = posSnap.child("min_app_version").getValue(String::class.java)
                    ?: posSnap.child("min_app_version_mobile").getValue(String::class.java)
                    ?: posSnap.child("min_app_version_desktop").getValue(String::class.java)
                    ?: "1.0.0"

                val esVersionObsoleta = esVersionSuperior(minVerPos, versionActual) || forzarObligatoria

                // 2. Consultar config_actualizaciones para la app específica
                val dbRef = FirebaseDatabase.getInstance().getReference("config_actualizaciones").child(nombreApp)
                dbRef.addListenerForSingleValueEvent(object : ValueEventListener {
                    override fun onDataChange(snapshot: DataSnapshot) {
                        if (snapshot.exists()) {
                            val versionNueva = snapshot.child("versionName").getValue(String::class.java) ?: ""
                            val urlApk = snapshot.child("apkUrl").getValue(String::class.java) ?: ""
                            val novedades = snapshot.child("novedades").getValue(String::class.java) ?: "Mejoras de estabilidad y nuevas funciones."
                            val esObligatoriaDb = snapshot.child("esObligatoria").getValue(Boolean::class.java) ?: false
                            val minVerApp = snapshot.child("minVersion").getValue(String::class.java) ?: ""
                            val esObsoletaFinal = esVersionObsoleta || (minVerApp.isNotEmpty() && esVersionSuperior(minVerApp, versionActual))
                            val repoGitHub = snapshot.child("githubOwnerRepo").getValue(String::class.java) ?: githubOwnerRepo

                            if (versionNueva.isNotEmpty() && esVersionSuperior(versionNueva, versionActual)) {
                                val info = ActualizacionInfo(
                                    hayNuevaVersion = true,
                                    versionActual = versionActual,
                                    versionNueva = versionNueva,
                                    novedades = novedades,
                                    urlDescargaApk = urlApk,
                                    esObligatoria = true // En app de empleados las actualizaciones son obligatorias
                                )
                                activity.runOnUiThread { mostrarDialogoActualizacion(activity, info) }
                                return
                            }

                            if (!repoGitHub.isNullOrEmpty()) {
                                consultarGitHubReleases(activity, repoGitHub, versionActual, mostrarToastSiNoHay, esObsoletaFinal, minVerPos, esObligatoriaDb)
                                return
                            }
                        } else if (!githubOwnerRepo.isNullOrEmpty()) {
                            consultarGitHubReleases(activity, githubOwnerRepo, versionActual, mostrarToastSiNoHay, esVersionObsoleta, minVerPos, false)
                            return
                        }

                        if (esVersionObsoleta) {
                            val info = ActualizacionInfo(
                                hayNuevaVersion = true,
                                versionActual = versionActual,
                                versionNueva = minVerPos,
                                novedades = "⚠️ Tu versión actual (v$versionActual) ha quedado obsoleta.\nLa versión mínima requerida es v$minVerPos. Debes actualizar la aplicación para continuar.",
                                urlDescargaApk = if (!githubOwnerRepo.isNullOrEmpty()) "https://github.com/$githubOwnerRepo/releases" else "",
                                esObligatoria = true
                            )
                            activity.runOnUiThread { mostrarDialogoActualizacion(activity, info) }
                            return
                        }

                        if (mostrarToastSiNoHay) {
                            activity.runOnUiThread {
                                Toast.makeText(activity, "✅ Tu aplicación está actualizada (v$versionActual)", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    override fun onCancelled(error: DatabaseError) {
                        if (!githubOwnerRepo.isNullOrEmpty()) {
                            consultarGitHubReleases(activity, githubOwnerRepo, versionActual, mostrarToastSiNoHay, esVersionObsoleta, minVerPos, false)
                        } else if (esVersionObsoleta) {
                            val info = ActualizacionInfo(
                                hayNuevaVersion = true,
                                versionActual = versionActual,
                                versionNueva = minVerPos,
                                novedades = "⚠️ Tu versión actual (v$versionActual) es inferior a la versión mínima requerida (v$minVerPos).",
                                urlDescargaApk = if (!githubOwnerRepo.isNullOrEmpty()) "https://github.com/$githubOwnerRepo/releases" else "",
                                esObligatoria = true
                            )
                            activity.runOnUiThread { mostrarDialogoActualizacion(activity, info) }
                        } else if (mostrarToastSiNoHay) {
                            activity.runOnUiThread {
                                Toast.makeText(activity, "No se pudo comprobar actualizaciones en este momento.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                })
            }

            override fun onCancelled(error: DatabaseError) {
                if (!githubOwnerRepo.isNullOrEmpty()) {
                    consultarGitHubReleases(activity, githubOwnerRepo, versionActual, mostrarToastSiNoHay, forzarObligatoria, "", false)
                }
            }
        })
    }

    /**
     * Consulta la API pública de GitHub Releases: https://api.github.com/repos/{owner}/{repo}/releases/latest
     */
    fun consultarGitHubReleases(
        activity: Activity,
        githubOwnerRepo: String,
        versionActual: String,
        mostrarToastSiNoHay: Boolean = false,
        forzarObligatoria: Boolean = false,
        versionMinimaRequerida: String = "",
        esObligatoriaDb: Boolean = false
    ) {
        val cleanRepo = githubOwnerRepo.replace("https://github.com/", "").trim().removeSuffix("/")
        Thread {
            try {
                val apiUrl = "https://api.github.com/repos/$cleanRepo/releases/latest"
                val url = URL(apiUrl)
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.setRequestProperty("Accept", "application/vnd.github.v3+json")
                conn.setRequestProperty("User-Agent", "JustPlay-InAppUpdater")
                conn.connectTimeout = 8000
                conn.readTimeout = 8000

                if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    val responseStr = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(responseStr)

                    val tagName = json.optString("tag_name", "").removePrefix("v").removePrefix("V").trim()
                    val body = json.optString("body", "Nuevas mejoras disponibles.")
                    val htmlUrl = json.optString("html_url", "")

                    // Buscar si hay un archivo APK en los assets de la release
                    var apkDownloadUrl = ""
                    val assets = json.optJSONArray("assets")
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val asset = assets.getJSONObject(i)
                            val name = asset.optString("name", "")
                            if (name.endsWith(".apk", ignoreCase = true) && name.contains("Employ", ignoreCase = true)) {
                                apkDownloadUrl = asset.optString("browser_download_url", "")
                                break
                            }
                        }
                        if (apkDownloadUrl.isEmpty()) {
                            for (i in 0 until assets.length()) {
                                val asset = assets.getJSONObject(i)
                                val name = asset.optString("name", "")
                                if (name.endsWith(".apk", ignoreCase = true)) {
                                    apkDownloadUrl = asset.optString("browser_download_url", "")
                                    break
                                }
                            }
                        }
                    }

                    // Si no hay APK directo, usar la URL de la página de release
                    if (apkDownloadUrl.isEmpty()) {
                        apkDownloadUrl = htmlUrl
                    }

                    val esObsoleta = forzarObligatoria || (versionMinimaRequerida.isNotEmpty() && esVersionSuperior(versionMinimaRequerida, versionActual))
                    val esNuevaDisponible = tagName.isNotEmpty() && esVersionSuperior(tagName, versionActual)

                    if (esNuevaDisponible) {
                        val info = ActualizacionInfo(
                            hayNuevaVersion = true,
                            versionActual = versionActual,
                            versionNueva = tagName,
                            novedades = body,
                            urlDescargaApk = apkDownloadUrl,
                            esObligatoria = true // En app de empleados las actualizaciones son obligatorias
                        )
                        activity.runOnUiThread { mostrarDialogoActualizacion(activity, info) }
                        return@Thread
                    }

                    if (esObsoleta) {
                        val info = ActualizacionInfo(
                            hayNuevaVersion = true,
                            versionActual = versionActual,
                            versionNueva = if (tagName.isNotEmpty() && esVersionSuperior(tagName, versionMinimaRequerida)) tagName else versionMinimaRequerida,
                            novedades = "⚠️ Tu versión actual (v$versionActual) es inferior a la versión mínima requerida (v$versionMinimaRequerida).\nDebes actualizar la aplicación para continuar.",
                            urlDescargaApk = apkDownloadUrl.ifEmpty { htmlUrl.ifEmpty { "https://github.com/$cleanRepo/releases" } },
                            esObligatoria = true
                        )
                        activity.runOnUiThread { mostrarDialogoActualizacion(activity, info) }
                        return@Thread
                    }
                } else if (forzarObligatoria || (versionMinimaRequerida.isNotEmpty() && esVersionSuperior(versionMinimaRequerida, versionActual))) {
                    val info = ActualizacionInfo(
                        hayNuevaVersion = true,
                        versionActual = versionActual,
                        versionNueva = versionMinimaRequerida,
                        novedades = "⚠️ Tu versión actual (v$versionActual) es inferior a la versión mínima requerida (v$versionMinimaRequerida).\nDebes actualizar la aplicación para continuar.",
                        urlDescargaApk = "https://github.com/$cleanRepo/releases",
                        esObligatoria = true
                    )
                    activity.runOnUiThread { mostrarDialogoActualizacion(activity, info) }
                    return@Thread
                }

                if (mostrarToastSiNoHay) {
                    activity.runOnUiThread {
                        Toast.makeText(activity, "✅ Tu aplicación está en la última versión (v$versionActual)", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                if (forzarObligatoria || (versionMinimaRequerida.isNotEmpty() && esVersionSuperior(versionMinimaRequerida, versionActual))) {
                    val info = ActualizacionInfo(
                        hayNuevaVersion = true,
                        versionActual = versionActual,
                        versionNueva = versionMinimaRequerida,
                        novedades = "⚠️ Tu versión actual (v$versionActual) es inferior a la versión mínima requerida (v$versionMinimaRequerida).\nDebes actualizar la aplicación para continuar.",
                        urlDescargaApk = "https://github.com/$cleanRepo/releases",
                        esObligatoria = true
                    )
                    activity.runOnUiThread { mostrarDialogoActualizacion(activity, info) }
                    return@Thread
                }
                if (mostrarToastSiNoHay) {
                    activity.runOnUiThread {
                        Toast.makeText(activity, "No se pudo conectar con el servidor de actualizaciones.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }.start()
    }

    /**
     * Muestra el cuadro de diálogo sugiriendo la descarga de la nueva versión.
     */
    fun mostrarDialogoActualizacion(activity: Activity, info: ActualizacionInfo) {
        if (activity.isFinishing || activity.isDestroyed) return

        if (info.esObligatoria) {
            try {
                // Desconectar inmediatamente de la base de datos para inutilizar la app obsoleta
                FirebaseDatabase.getInstance().goOffline()
            } catch (_: Exception) {}
        }

        try {
            if (dialogoActual?.isShowing == true) {
                dialogoActual?.dismiss()
            }
        } catch (_: Exception) {}

        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_actualizacion_app, null)
        val dialog = AlertDialog.Builder(activity)
            .setView(dialogView)
            .setCancelable(!info.esObligatoria)
            .create()

        if (info.esObligatoria) {
            dialog.setCanceledOnTouchOutside(false)
            dialog.setOnKeyListener { _, keyCode, _ ->
                keyCode == android.view.KeyEvent.KEYCODE_BACK
            }
        }

        dialogoActual = dialog
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val tvVersiones = dialogView.findViewById<TextView>(R.id.tvUpdateVersiones)
        val tvNovedades = dialogView.findViewById<TextView>(R.id.tvUpdateNovedades)
        val pbDescarga = dialogView.findViewById<ProgressBar>(R.id.pbUpdateDescarga)
        val tvEstadoDescarga = dialogView.findViewById<TextView>(R.id.tvUpdateEstadoDescarga)
        val btnDescargarInstalar = dialogView.findViewById<Button>(R.id.btnUpdateDescargarInstalar)
        val btnNavegador = dialogView.findViewById<Button>(R.id.btnUpdateNavegador)
        val btnMasTarde = dialogView.findViewById<Button>(R.id.btnUpdateMasTarde)

        tvVersiones.text = "v${info.versionActual}  ➔  v${info.versionNueva}"
        tvNovedades.text = if (info.novedades.isNotBlank()) info.novedades else "• Corrección de errores y optimizaciones generales."

        if (info.esObligatoria) {
            btnMasTarde.visibility = View.GONE
        } else {
            btnMasTarde.setOnClickListener { dialog.dismiss() }
        }

        btnNavegador.setOnClickListener {
            try {
                val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(info.urlDescargaApk))
                activity.startActivity(browserIntent)
            } catch (e: Exception) {
                Toast.makeText(activity, "No se pudo abrir el navegador", Toast.LENGTH_SHORT).show()
            }
        }

        btnDescargarInstalar.setOnClickListener {
            if (info.urlDescargaApk.endsWith(".apk", ignoreCase = true)) {
                // Descarga e instalación directa in-app
                btnDescargarInstalar.isEnabled = false
                btnDescargarInstalar.text = "⏳ Descargando..."
                pbDescarga.visibility = View.VISIBLE
                tvEstadoDescarga.visibility = View.VISIBLE

                descargarEInstalarApk(activity, info.urlDescargaApk, info.versionNueva, pbDescarga, tvEstadoDescarga) { exito ->
                    if (!exito) {
                        btnDescargarInstalar.isEnabled = true
                        btnDescargarInstalar.text = "⬇️ Reintentar Descarga"
                    }
                }
            } else {
                // Si es un enlace web o repositorio
                try {
                    val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(info.urlDescargaApk))
                    activity.startActivity(browserIntent)
                } catch (_: Exception) {}
            }
        }

        dialog.show()
    }

    /**
     * Descarga el APK directamente en el almacenamiento interno de la app e inicia el instalador de Android.
     * Incluye seguimiento exhaustivo de redirecciones HTTP (301/302/307/308 de GitHub y AWS S3).
     */
    private fun descargarEInstalarApk(
        activity: Activity,
        apkUrl: String,
        versionNueva: String,
        progressBar: ProgressBar,
        tvEstado: TextView,
        onResultado: (Boolean) -> Unit
    ) {
        Thread {
            try {
                var currentUrl = apkUrl
                var conn: HttpURLConnection? = null
                var redirects = 0
                val maxRedirects = 8

                while (redirects < maxRedirects) {
                    val u = URL(currentUrl)
                    val c = u.openConnection() as HttpURLConnection
                    c.instanceFollowRedirects = true
                    c.connectTimeout = 20000
                    c.readTimeout = 30000
                    c.setRequestProperty("User-Agent", "JustPlay-InAppUpdater")
                    c.connect()

                    val status = c.responseCode
                    if (status == HttpURLConnection.HTTP_MOVED_TEMP ||
                        status == HttpURLConnection.HTTP_MOVED_PERM ||
                        status == HttpURLConnection.HTTP_SEE_OTHER ||
                        status == 307 || status == 308
                    ) {
                        val newLocation = c.getHeaderField("Location")
                        c.disconnect()
                        if (!newLocation.isNullOrEmpty()) {
                            currentUrl = if (newLocation.startsWith("http://") || newLocation.startsWith("https://")) {
                                newLocation
                            } else {
                                URL(u, newLocation).toString()
                            }
                            redirects++
                            continue
                        }
                    }

                    conn = c
                    break
                }

                if (conn == null || conn.responseCode != HttpURLConnection.HTTP_OK) {
                    val code = conn?.responseCode ?: -1
                    conn?.disconnect()
                    activity.runOnUiThread {
                        Toast.makeText(activity, "Error al conectar con el servidor de descarga (HTTP $code)", Toast.LENGTH_LONG).show()
                        tvEstado.text = "❌ Error HTTP $code al descargar. Usa el botón de navegador."
                        onResultado(false)
                    }
                    return@Thread
                }

                val fileLength = conn.contentLength
                val downloadsDir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: activity.filesDir
                val apkFile = File(downloadsDir, "justplay-update-v$versionNueva.apk")
                if (apkFile.exists()) apkFile.delete()

                val input = conn.inputStream
                val fos = FileOutputStream(apkFile)

                val data = ByteArray(8192)
                var total: Long = 0
                var count: Int

                while (input.read(data).also { count = it } != -1) {
                    total += count.toLong()
                    if (fileLength > 0) {
                        val progress = ((total * 100) / fileLength).toInt().coerceIn(0, 100)
                        activity.runOnUiThread {
                            progressBar.progress = progress
                            tvEstado.text = "Descargando: $progress% (${total / (1024 * 1024)}MB / ${fileLength / (1024 * 1024)}MB)"
                        }
                    }
                    fos.write(data, 0, count)
                }

                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {}
                fos.close()
                input.close()
                conn.disconnect()

                // Validar que el archivo descargado no esté corrupto ni vacío (mínimo 500 KB para un APK)
                if (!apkFile.exists() || apkFile.length() < 500_000L) {
                    activity.runOnUiThread {
                        tvEstado.text = "❌ Paquete de actualización incompleto o dañado."
                        Toast.makeText(activity, "El archivo descargado está incompleto. Usa el botón navegador.", Toast.LENGTH_LONG).show()
                        onResultado(false)
                    }
                    return@Thread
                }

                apkFile.setReadable(true, false)

                activity.runOnUiThread {
                    tvEstado.text = "✅ Descarga completa. Abriendo instalador..."
                    instalarApkDescargado(activity, apkFile)
                    onResultado(true)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                activity.runOnUiThread {
                    tvEstado.text = "❌ Error en la descarga: ${e.localizedMessage}"
                    Toast.makeText(activity, "Error de descarga: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
                    onResultado(false)
                }
            }
        }.start()
    }

    /**
     * Lanza el instalador de paquetes de Android mediante FileProvider otorgando permisos explícitos.
     */
    fun instalarApkDescargado(activity: Activity, apkFile: File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (!activity.packageManager.canRequestPackageInstalls()) {
                    Toast.makeText(activity, "Por favor autoriza instalar actualizaciones para Just Play", Toast.LENGTH_LONG).show()
                    val settingsIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                        data = Uri.parse("package:${activity.packageName}")
                    }
                    activity.startActivity(settingsIntent)
                }
            }

            val apkUri: Uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.provider",
                apkFile
            )

            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }

            val resInfoList = activity.packageManager.queryIntentActivities(installIntent, 0)
            for (resolveInfo in resInfoList) {
                val pkg = resolveInfo.activityInfo.packageName
                activity.grantUriPermission(pkg, apkUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            activity.startActivity(installIntent)
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(activity, "No se pudo iniciar el instalador: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Obtiene la versión actual instalada en el dispositivo.
     */
    fun obtenerVersionAppActual(context: Context): String {
        return try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pInfo.versionName ?: "1.1.13"
        } catch (e: Exception) {
            "1.1.13"
        }
    }

    /**
     * Compara dos cadenas de versión semántica (ej. "1.1.0" > "1.0.0", "2.0" > "1.9").
     */
    fun esVersionSuperior(versionOnline: String, versionLocal: String): Boolean {
        try {
            val partesOnline = versionOnline.removePrefix("v").removePrefix("V").trim().split(".")
            val partesLocal = versionLocal.removePrefix("v").removePrefix("V").trim().split(".")

            val maxLen = maxOf(partesOnline.size, partesLocal.size)
            for (i in 0 until maxLen) {
                val numOnline = partesOnline.getOrNull(i)?.toIntOrNull() ?: 0
                val numLocal = partesLocal.getOrNull(i)?.toIntOrNull() ?: 0

                if (numOnline > numLocal) return true
                if (numOnline < numLocal) return false
            }
            return false
        } catch (e: Exception) {
            return versionOnline > versionLocal
        }
    }
}
