package es.tejelonsos.orgnotes

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Guarda el último cierre inesperado en almacenamiento interno para poder
 * verlo y copiarlo desde Ajustes → «Último error». No envía nada a ningún
 * sitio: el informe solo sale del dispositivo si el usuario lo copia.
 */
object CrashLog {

    private const val FILE_NAME = "last-crash.txt"
    private const val MAX_CHARS = 12_000

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(appContext, thread, error) }
            // Después de registrar, se delega en el manejador del sistema:
            // la app se cierra igual, pero queda constancia del motivo.
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    /** Registra un error recuperado (p. ej. fallo al renderizar una nota). */
    fun record(context: Context, where: String, error: Throwable) {
        runCatching {
            val text = buildString {
                append(header(context))
                append("Tipo: error recuperado en ").append(where).append('\n')
                append(stackText(error))
            }
            file(context).writeText(text.take(MAX_CHARS), Charsets.UTF_8)
        }
    }

    fun read(context: Context): String? = runCatching {
        file(context).takeIf { it.exists() && it.length() > 0 }
            ?.readText(Charsets.UTF_8)
            ?.take(MAX_CHARS)
    }.getOrNull()

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }

    private fun write(context: Context, thread: Thread, error: Throwable) {
        val text = buildString {
            append(header(context))
            append("Tipo: cierre inesperado\n")
            append("Hilo: ").append(thread.name).append('\n')
            append(stackText(error))
        }
        file(context).writeText(text.take(MAX_CHARS), Charsets.UTF_8)
    }

    private fun header(context: Context): String {
        val version = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${info.longVersionCode})"
        }.getOrDefault("?")
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            .format(Date())
        return "Fecha: $date\nVersión: $version\n"
    }

    private fun stackText(error: Throwable): String {
        val trace = error.stackTraceToString()
        return "Excepción: ${error.javaClass.name}: ${error.message ?: ""}\n$trace"
    }

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)
}

/** Application: instala el registro de cierres antes que cualquier pantalla. */
class OrgNotesApp : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
}
