package es.tejelonsos.orgnotes

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Autoactualización de Org Notes desde las releases de GitHub.
 *
 * Sin autenticación: GET https://api.github.com/repos/sherlockes/org-notes/releases/latest
 * Se compara semánticamente el `tag_name` (vX.Y.Z o X.Y.Z) con la versión
 * instalada y, si hay una mayor, se descarga el asset .apk de la release
 * verificando su SHA-256 cuando GitHub publica el `digest` del asset.
 *
 * Solo se aceptan URLs HTTPS de github.com, api.github.com,
 * objects.githubusercontent.com o *.githubusercontent.com, también en las
 * redirecciones de la descarga (GitHub redirige el APK a
 * objects.githubusercontent.com o release-assets.githubusercontent.com).
 *
 * La instalación se hace con PackageInstaller; Android pedirá una única
 * confirmación al usuario. Al ser el mismo paquete y la misma firma, se
 * conservan los datos de la app.
 */
class UpdateManager(private val activity: Activity) {

    private data class RemoteVersion(
        val versionName: String,
        val apkUrl: String?,
        val sha256: String?,
        val notes: String?
    )

    private var checking = false
    private var downloading = false

    @Volatile
    private var downloadCancelled = false

    // APK ya descargado y verificado esperando el permiso de instalación.
    private var pendingInstallFile: File? = null

    val currentVersionName: String
        get() = try {
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "?"
        } catch (e: Exception) {
            "?"
        }

    /**
     * Comprueba si hay versión nueva en segundo plano.
     * [manual] = el usuario pulsó «Buscar actualización»: se avisa también si
     * ya está al día o si falla (incluido el 404 de «aún no hay releases»), y
     * se ignora la versión antes rechazada. En automático, los errores son
     * silenciosos y no se repite el aviso de una versión ya rechazada con
     * «Ahora no».
     */
    fun checkForUpdate(manual: Boolean) {
        if (checking || downloading) return
        checking = true
        Thread {
            val result = runCatching { fetchLatestRelease() }
            activity.runOnUiThread {
                checking = false
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val remote = result.getOrNull()
                when {
                    remote == null -> {
                        if (manual) {
                            val error = result.exceptionOrNull()
                            if (error is UpdateHttpException && error.code == 404) {
                                toast("Todavía no hay ninguna versión publicada en GitHub.")
                            } else if (error is UpdateHttpException) {
                                toast(
                                    "No se pudo comprobar si hay actualizaciones " +
                                        "(HTTP ${error.code}). Revisa la conexión."
                                )
                            } else {
                                toast("No se pudo comprobar si hay actualizaciones. Revisa la conexión.")
                            }
                        }
                    }
                    !isNewer(remote.versionName, currentVersionName) -> {
                        if (manual) {
                            toast("Ya tienes la última versión ($currentVersionName).")
                        }
                    }
                    !manual && remote.versionName == rejectedVersion() -> {
                        // Ya dijo «Ahora no» para esta versión: no insistir.
                    }
                    remote.apkUrl == null -> {
                        if (manual) {
                            toast(
                                "Hay una versión nueva (${remote.versionName}), pero la " +
                                    "release de GitHub no incluye ningún APK para descargar."
                            )
                        }
                    }
                    else -> showUpdateDialog(remote)
                }
            }
        }.start()
    }

    /** Al volver de Ajustes tras conceder el permiso de instalación. */
    fun onResume() {
        val file = pendingInstallFile ?: return
        if (!file.exists()) {
            pendingInstallFile = null
            return
        }
        if (activity.packageManager.canRequestPackageInstalls()) {
            pendingInstallFile = null
            AlertDialog.Builder(activity)
                .setTitle("Instalar actualización")
                .setMessage("Permiso concedido. ¿Instalar ahora la nueva versión de Org Notes?")
                .setPositiveButton("Instalar") { _, _ -> installApk(file) }
                .setNegativeButton("Ahora no", null)
                .show()
        }
    }

    // ------------------------------------------------------------- comprobación

    private fun fetchLatestRelease(): RemoteVersion {
        val connection = openFollowingRedirects(
            LATEST_RELEASE_URL,
            accept = "application/vnd.github+json"
        )
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw UpdateHttpException(code, "HTTP $code al consultar la última release")
            }
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val tagName = json.optString("tag_name").trim()
            val versionName = normalizeVersion(tagName)
                ?: throw IllegalStateException(
                    "La última release no tiene una etiqueta de versión válida: «$tagName»"
                )

            var apkUrl: String? = null
            var sha256: String? = null
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    if (!name.endsWith(".apk", ignoreCase = true)) continue
                    val url = asset.optString("browser_download_url").trim()
                    if (url.isBlank()) continue
                    requireAllowedHttpsUrl(url)
                    apkUrl = url
                    sha256 = parseDigest(asset.optString("digest"))
                    break
                }
            }

            return RemoteVersion(
                versionName = versionName,
                apkUrl = apkUrl,
                sha256 = sha256,
                notes = json.optString("body").trim().takeIf { it.isNotBlank() }
            )
        } finally {
            connection.disconnect()
        }
    }

    /** «sha256:<hex>» -> hex en minúsculas; cualquier otro formato se ignora. */
    private fun parseDigest(digest: String): String? {
        val hex = digest.trim().lowercase().removePrefix("sha256:")
        if (hex == digest.trim().lowercase()) return null
        return hex.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    }

    // ------------------------------------------------------------- versiones

    /** vX.Y.Z o X.Y.Z -> "X.Y.Z"; null si no es una versión numérica. */
    private fun normalizeVersion(raw: String): String? {
        val parts = parseVersion(raw) ?: return null
        return parts.joinToString(".")
    }

    private fun parseVersion(raw: String): List<Int>? {
        var cleaned = raw.trim()
        if (cleaned.startsWith("v") || cleaned.startsWith("V")) {
            cleaned = cleaned.substring(1).trim()
        }
        if (cleaned.isBlank()) return null
        val parts = cleaned.split(".").map { it.toIntOrNull() ?: return null }
        if (parts.any { it < 0 }) return null
        return parts
    }

    /** Comparación semántica: 1.10.0 > 1.9.9, 1.2 == 1.2.0. */
    private fun isNewer(remote: String, current: String): Boolean {
        val remoteParts = parseVersion(remote) ?: return false
        val currentParts = parseVersion(current) ?: listOf(0, 0, 0)
        for (i in 0 until maxOf(remoteParts.size, currentParts.size)) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    private fun rejectedVersion(): String? =
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_REJECTED_VERSION, null)

    private fun rememberRejected(versionName: String) {
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_REJECTED_VERSION, versionName).apply()
    }

    private fun showUpdateDialog(remote: RemoteVersion) {
        val message = buildString {
            append("Hay una nueva versión de Org Notes: ${remote.versionName} ")
            append("(tienes la $currentVersionName).")
            if (!remote.notes.isNullOrBlank()) {
                append("\n\n").append(trimNotes(remote.notes))
            }
            append("\n\nSe descargará e instalará sin perder tus datos; ")
            append("Android te pedirá confirmar la instalación.")
        }
        AlertDialog.Builder(activity)
            .setTitle("Nueva versión ${remote.versionName} disponible")
            .setMessage(message)
            .setPositiveButton("Actualizar") { _, _ -> downloadAndInstall(remote) }
            .setNegativeButton("Ahora no") { _, _ -> rememberRejected(remote.versionName) }
            .setOnCancelListener { rememberRejected(remote.versionName) }
            .show()
    }

    private fun trimNotes(notes: String): String {
        val trimmed = notes.trim()
        return if (trimmed.length <= MAX_NOTES_LENGTH) {
            trimmed
        } else {
            trimmed.substring(0, MAX_NOTES_LENGTH).trimEnd() + "…"
        }
    }

    // ------------------------------------------------------------- red

    private fun requireAllowedHttpsUrl(url: String) {
        val uri = Uri.parse(url)
        val host = uri.host?.lowercase()
        val allowed = uri.scheme.equals("https", ignoreCase = true) && host != null && (
            host == "github.com" ||
                host == "api.github.com" ||
                host == "objects.githubusercontent.com" ||
                host.endsWith(".githubusercontent.com")
            )
        require(allowed) { "URL de actualización fuera de los hosts de GitHub permitidos" }
    }

    /**
     * Abre la conexión siguiendo redirecciones a mano, validando que cada
     * destino siga siendo HTTPS en un host de GitHub permitido. Devuelve la
     * conexión final ya conectada; el llamante la lee y la desconecta.
     */
    private fun openFollowingRedirects(url: String, accept: String): HttpURLConnection {
        var currentUrl = url
        repeat(MAX_REDIRECTS + 1) {
            requireAllowedHttpsUrl(currentUrl)
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "OrgNotes-Android/$currentVersionName")
            }
            val code = connection.responseCode
            if (code !in REDIRECT_CODES) return connection
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            if (location.isNullOrBlank()) {
                throw IllegalStateException("Redirección sin destino (HTTP $code)")
            }
            // Resuelve rutas relativas contra la URL actual.
            currentUrl = URL(URL(currentUrl), location).toString()
        }
        throw IllegalStateException("Demasiadas redirecciones al descargar la actualización")
    }

    // ------------------------------------------------------------- descarga

    private fun downloadAndInstall(remote: RemoteVersion) {
        if (downloading) return
        downloading = true
        downloadCancelled = false

        val padding = (24 * activity.resources.displayMetrics.density).toInt()
        val statusText = TextView(activity).apply { text = "Descargando actualización…" }
        val progressBar = ProgressBar(
            activity, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            isIndeterminate = true
        }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(statusText)
            addView(progressBar)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Actualizando Org Notes")
            .setView(layout)
            .setNegativeButton("Cancelar") { _, _ -> downloadCancelled = true }
            .setCancelable(false)
            .show()

        Thread {
            val result = runCatching {
                downloadApk(remote) { percent ->
                    activity.runOnUiThread {
                        if (percent >= 0) {
                            progressBar.isIndeterminate = false
                            progressBar.progress = percent
                            statusText.text = "Descargando actualización… $percent %"
                        }
                    }
                }
            }
            activity.runOnUiThread {
                downloading = false
                dialog.dismiss()
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.fold(
                    onSuccess = { file -> requestInstall(file) },
                    onFailure = { error ->
                        if (!downloadCancelled) {
                            toast("No se pudo descargar la actualización: ${error.message}")
                        }
                    }
                )
            }
        }.start()
    }

    private fun downloadApk(remote: RemoteVersion, onProgress: (Int) -> Unit): File {
        val apkUrl = remote.apkUrl
            ?: throw IllegalStateException("La release no incluye ningún APK")
        requireAllowedHttpsUrl(apkUrl)
        val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "org-notes.apk")
        val temp = File(dir, "org-notes.apk.tmp")
        val connection = openFollowingRedirects(
            apkUrl,
            accept = "application/octet-stream, application/vnd.android.package-archive"
        )
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw UpdateHttpException(code, "HTTP $code al descargar el APK")
            }
            val total = connection.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (downloadCancelled) throw IllegalStateException("Descarga cancelada")
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        if (total > 0) {
                            val percent = (downloaded * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            if (downloaded == 0L) throw IllegalStateException("El APK descargado está vacío")
            val expected = remote.sha256?.lowercase()
            if (expected != null) {
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (actual != expected) {
                    throw IllegalStateException(
                        "La suma SHA-256 no coincide; descarga descartada por seguridad"
                    )
                }
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            return target
        } catch (e: Exception) {
            temp.delete()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    // ------------------------------------------------------------- instalación

    private fun requestInstall(file: File) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            pendingInstallFile = file
            AlertDialog.Builder(activity)
                .setTitle("Permiso de instalación")
                .setMessage(
                    "Para actualizarse sola, Org Notes necesita permiso para instalar " +
                        "aplicaciones. Actívalo en Ajustes («Permitir desde esta fuente») " +
                        "y vuelve a la app: la actualización ya está descargada."
                )
                .setPositiveButton("Abrir Ajustes") { _, _ -> openInstallPermissionSettings() }
                .setNegativeButton("Ahora no") { _, _ -> pendingInstallFile = null }
                .show()
            return
        }
        installApk(file)
    }

    private fun openInstallPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${activity.packageName}")
        )
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            try {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
            } catch (e2: Exception) {
                toast("Abre Ajustes → Aplicaciones → Org Notes → Instalar aplicaciones desconocidas.")
            }
        }
    }

    private fun installApk(file: File) {
        val installer = activity.packageManager.packageInstaller
        var session: PackageInstaller.Session? = null
        try {
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply {
                setAppPackageName(activity.packageName)
                setAppLabel("Org Notes")
            }
            val sessionId = installer.createSession(params)
            session = installer.openSession(sessionId)
            session.openWrite("org-notes.apk", 0, file.length()).use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
                session.fsync(output)
            }
            val statusIntent = Intent(activity, InstallReceiver::class.java).apply {
                action = InstallReceiver.ACTION_INSTALL_STATUS
            }
            val pendingIntent = PendingIntent.getBroadcast(
                activity,
                sessionId,
                statusIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            session.commit(pendingIntent.intentSender)
            toast("Instalando actualización… confirma en la pantalla del sistema.")
        } catch (e: Exception) {
            try {
                session?.abandon()
            } catch (ignored: Exception) {
                // La sesión ya no existe; nada que abandonar.
            }
            toast("No se pudo iniciar la instalación: ${e.message}")
        } finally {
            try {
                session?.close()
            } catch (ignored: Exception) {
                // Ya cerrada.
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }

    private class UpdateHttpException(val code: Int, message: String) :
        IllegalStateException(message)

    companion object {
        private const val LATEST_RELEASE_URL =
            "https://api.github.com/repos/sherlockes/org-notes/releases/latest"
        private const val PREFS = "orgnotes_updates"
        private const val KEY_REJECTED_VERSION = "rejected_version"
        private const val MAX_NOTES_LENGTH = 1500
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
