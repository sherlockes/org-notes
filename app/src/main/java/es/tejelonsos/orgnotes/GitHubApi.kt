package es.tejelonsos.orgnotes

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Error de la API de GitHub con mensaje listo para mostrar en español. */
class GitHubException(val code: Int, message: String) : IOException(message)

data class TreeEntry(val path: String, val sha: String, val size: Long)

/**
 * Cliente mínimo de la API REST de GitHub (api.github.com) con
 * HttpURLConnection. Todas las llamadas son bloqueantes: usar en un hilo
 * de fondo. El token solo viaja en la cabecera Authorization a api.github.com.
 */
class GitHubApi(private val token: String) {

    /** Login del dueño del token. Valida el token de paso. */
    fun currentUserLogin(): String {
        val json = JSONObject(request("GET", "/user"))
        return json.optString("login").takeIf { it.isNotBlank() }
            ?: throw GitHubException(0, "GitHub no devolvió el usuario del token.")
    }

    /** Comprueba que el repo existe y el token puede verlo. */
    fun checkRepo(owner: String, repo: String) {
        request("GET", "/repos/${enc(owner)}/${enc(repo)}")
    }

    /** Crea un repositorio privado en la cuenta del token. Devuelve el login. */
    fun createRepo(name: String, description: String): String {
        val body = JSONObject()
            .put("name", name)
            .put("description", description)
            .put("private", true)
            .put("auto_init", false)
        val json = JSONObject(request("POST", "/user/repos", body.toString()))
        return json.optJSONObject("owner")?.optString("login")
            ?.takeIf { it.isNotBlank() }
            ?: throw GitHubException(0, "GitHub creó el repo pero no devolvió su propietario.")
    }

    /** Árbol recursivo de la rama: solo entradas tipo blob. */
    fun tree(owner: String, repo: String, branch: String): List<TreeEntry> {
        val body = request(
            "GET",
            "/repos/${enc(owner)}/${enc(repo)}/git/trees/${enc(branch)}?recursive=1"
        )
        val json = JSONObject(body)
        if (json.optBoolean("truncated", false)) {
            throw GitHubException(
                0,
                "El repositorio es demasiado grande: GitHub truncó el árbol de ficheros."
            )
        }
        val array: JSONArray = json.optJSONArray("tree") ?: JSONArray()
        val result = mutableListOf<TreeEntry>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            if (item.optString("type") == "blob") {
                val path = item.optString("path")
                val sha = item.optString("sha")
                if (path.isBlank() || sha.isBlank()) continue
                result.add(TreeEntry(path = path, sha = sha, size = item.optLong("size", 0)))
            }
        }
        return result
    }

    /** Contenido crudo de un fichero (Contents API con Accept raw). */
    fun rawFile(owner: String, repo: String, path: String, branch: String): ByteArray {
        return requestBytes(
            "GET",
            "/repos/${enc(owner)}/${enc(repo)}/contents/${encPath(path)}?ref=${enc(branch)}",
            accept = "application/vnd.github.raw+json"
        )
    }

    data class RemoteFile(val sha: String, val content: String)

    /** Fichero vía Contents API (sha + contenido decodificado), o null si no existe. */
    fun getFile(owner: String, repo: String, path: String, branch: String): RemoteFile? {
        val body = try {
            request(
                "GET",
                "/repos/${enc(owner)}/${enc(repo)}/contents/${encPath(path)}?ref=${enc(branch)}"
            )
        } catch (e: GitHubException) {
            if (e.code == 404) return null
            throw e
        }
        val json = JSONObject(body)
        val encoded = json.optString("content", "").replace("\n", "")
        val content = if (encoded.isEmpty()) "" else runCatching {
            String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrElse {
            throw GitHubException(0, "GitHub devolvió el fichero en un formato no legible.")
        }
        val sha = json.optString("sha").takeIf { it.isNotBlank() }
            ?: throw GitHubException(0, "GitHub no devolvió el SHA del fichero.")
        return RemoteFile(sha = sha, content = content)
    }

    /**
     * Crea o actualiza un fichero vía Contents API.
     * [sha] es el SHA actual si el fichero existe (null para crearlo);
     * si el fichero cambió desde que se leyó, GitHub responde 409/422.
     */
    /**
     * Devuelve el SHA nuevo del fichero tras el commit (o null si GitHub no
     * lo incluye en la respuesta), para actualizar la caché sin resincronizar.
     */
    fun putFile(
        owner: String,
        repo: String,
        path: String,
        branch: String,
        content: String,
        message: String,
        sha: String?
    ): String? {
        val body = JSONObject()
            .put("message", message)
            .put(
                "content",
                Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            )
            .put("branch", branch)
        if (sha != null) body.put("sha", sha)
        val response = request(
            "PUT",
            "/repos/${enc(owner)}/${enc(repo)}/contents/${encPath(path)}",
            body.toString()
        )
        return runCatching {
            JSONObject(response).optJSONObject("content")?.optString("sha")
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /** Borra un fichero vía Contents API. [sha] es su SHA actual en GitHub. */
    fun deleteFile(
        owner: String,
        repo: String,
        path: String,
        branch: String,
        sha: String,
        message: String
    ) {
        val body = JSONObject()
            .put("message", message)
            .put("sha", sha)
            .put("branch", branch)
        request(
            "DELETE",
            "/repos/${enc(owner)}/${enc(repo)}/contents/${encPath(path)}",
            body.toString()
        )
    }

    // ------------------------------------------------------------------ base

    private fun request(method: String, path: String, jsonBody: String? = null): String {
        return String(requestBytes(method, path, jsonBody), Charsets.UTF_8)
    }

    private fun requestBytes(
        method: String,
        path: String,
        jsonBody: String? = null,
        accept: String = "application/vnd.github+json"
    ): ByteArray {
        val connection = (URL(API_BASE + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", accept)
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "OrgNotes-Android")
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (jsonBody != null) {
                connection.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            if (code in 200..299) {
                val declared = connection.contentLengthLong
                if (declared > MAX_RESPONSE_BYTES) {
                    throw GitHubException(
                        0,
                        "Fichero demasiado grande para la app " +
                            "(${declared / (1024 * 1024)} MB)."
                    )
                }
                return connection.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        total += read
                        if (total > MAX_RESPONSE_BYTES) {
                            throw GitHubException(
                                0, "Fichero demasiado grande para la app."
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                }
            }
            val errorBody = runCatching {
                connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull().orEmpty()
            throw GitHubException(code, friendlyMessage(code, errorBody, connection))
        } catch (e: GitHubException) {
            throw e
        } catch (e: IOException) {
            throw GitHubException(0, "Sin conexión con GitHub: ${e.message ?: "error de red"}")
        } finally {
            connection.disconnect()
        }
    }

    private fun friendlyMessage(code: Int, body: String, connection: HttpURLConnection): String {
        val apiMessage = runCatching { JSONObject(body).optString("message") }
            .getOrNull()?.takeIf { it.isNotBlank() }
        return when (code) {
            401 -> "Token de GitHub no válido o caducado (401). Revisa el token en ajustes."
            403, 429 -> {
                val remaining = connection.getHeaderField("X-RateLimit-Remaining")
                val reset = connection.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()
                if (remaining == "0" && reset != null) {
                    val hora = SimpleDateFormat("HH:mm", Locale.getDefault())
                        .format(Date(reset * 1000))
                    "Límite de la API de GitHub alcanzado (403). Se restablece a las $hora."
                } else {
                    "GitHub denegó la operación (403): ${apiMessage ?: "permisos insuficientes del token"}"
                }
            }
            404 -> "No encontrado en GitHub (404): revisa propietario, repositorio y que el token tenga acceso a ese repo."
            409, 422 -> "Conflicto en GitHub ($code): ${apiMessage ?: "el fichero cambió o ya existe"}"
            else -> "Error de GitHub ($code)${apiMessage?.let { ": $it" } ?: ""}"
        }
    }

    private fun enc(segment: String): String =
        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    private fun encPath(path: String): String =
        path.split('/').joinToString("/") { enc(it) }

    companion object {
        private const val API_BASE = "https://api.github.com"
        private const val MAX_RESPONSE_BYTES = 16L * 1024 * 1024
    }
}
