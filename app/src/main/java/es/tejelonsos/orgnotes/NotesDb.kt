package es.tejelonsos.orgnotes

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Nota completa en caché local (con contenido, posiblemente recortado). */
data class Note(
    val path: String,
    val sha: String,
    val title: String,
    val noteId: String?,
    val tags: List<String>,
    val content: String,
    val outgoingIds: List<String>,
    val outgoingFiles: List<String>,
    /** true si [content] se recortó al leerlo por ser una nota enorme. */
    val contentTruncated: Boolean = false
)

/** Metadatos de una nota sin su contenido: para lista, búsqueda y backlinks. */
data class NoteSummary(
    val path: String,
    val sha: String,
    val title: String,
    val noteId: String?,
    val tags: List<String>,
    val outgoingIds: List<String>,
    val outgoingFiles: List<String>
)

/**
 * Caché local SQLite de las notas sincronizadas: permite trabajar offline
 * (lista, búsqueda, lectura y backlinks sin red).
 *
 * Importante para no cerrar la app con repos reales: la lista, la búsqueda
 * y los backlinks trabajan solo con metadatos, sin cargar el contenido de
 * todas las notas en memoria. El contenido se lee nota a nota y recortado
 * en SQL, porque una fila mayor que la ventana del cursor (~2 MB) hace que
 * Android lance SQLiteBlobTooBigException al leerla.
 */
class NotesDb(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val lock = Any()

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        // WAL: leer la lista mientras la sincronización escribe no bloquea.
        runCatching { db.enableWriteAheadLogging() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE notes (
                path TEXT PRIMARY KEY,
                sha TEXT NOT NULL,
                title TEXT NOT NULL,
                note_id TEXT,
                tags TEXT NOT NULL DEFAULT '',
                content TEXT NOT NULL,
                outgoing_ids TEXT NOT NULL DEFAULT '',
                outgoing_files TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_notes_id ON notes(note_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS notes")
        onCreate(db)
    }

    /** Mapa ruta -> sha de lo cacheado, para sincronizar solo cambios. */
    fun shaByPath(): Map<String, String> = synchronized(lock) {
        val result = mutableMapOf<String, String>()
        readableDatabase.query("notes", arrayOf("path", "sha"), null, null, null, null, null)
            .use { cursor ->
                while (cursor.moveToNext()) {
                    val path = cursor.getString(0) ?: continue
                    result[path] = cursor.getString(1) ?: ""
                }
            }
        result
    }

    fun upsert(note: Note) = synchronized(lock) {
        val values = ContentValues().apply {
            put("path", note.path)
            put("sha", note.sha)
            put("title", note.title)
            put("note_id", note.noteId)
            put("tags", note.tags.joinToString(SEP))
            put("content", note.content)
            put("outgoing_ids", note.outgoingIds.joinToString(SEP))
            put("outgoing_files", note.outgoingFiles.joinToString(SEP))
        }
        writableDatabase.insertWithOnConflict(
            "notes", null, values, SQLiteDatabase.CONFLICT_REPLACE
        )
        Unit
    }

    fun deletePaths(paths: Collection<String>) = synchronized(lock) {
        if (paths.isEmpty()) return@synchronized
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (path in paths) db.delete("notes", "path = ?", arrayOf(path))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deletePath(path: String) = deletePaths(listOf(path))

    fun count(): Int = synchronized(lock) {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM notes", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun allSummaries(): List<NoteSummary> = querySummaries(null, null)

    /** Búsqueda por título, etiquetas, ruta y contenido (sin distinguir mayúsculas). */
    fun search(query: String): List<NoteSummary> {
        val q = query.trim()
        if (q.isEmpty()) return allSummaries()
        val like = "%${q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")}%"
        return querySummaries(
            "title LIKE ? ESCAPE '\\' OR tags LIKE ? ESCAPE '\\' " +
                "OR path LIKE ? ESCAPE '\\' OR content LIKE ? ESCAPE '\\'",
            arrayOf(like, like, like, like)
        )
    }

    /**
     * Nota completa para el lector. El contenido se recorta en SQL a
     * [MAX_CONTENT_CHARS] para que una nota enorme no reviente la ventana
     * del cursor ni la memoria al renderizarla.
     */
    fun noteByPath(path: String): Note? = synchronized(lock) {
        readableDatabase.query(
            "notes",
            arrayOf(
                "path", "sha", "title", "note_id", "tags",
                "substr(content, 1, ${MAX_CONTENT_CHARS + 1})",
                "length(content)", "outgoing_ids", "outgoing_files"
            ),
            "path = ?", arrayOf(path), null, null, null, "1"
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@synchronized null
            val content = cursor.getString(5) ?: ""
            val totalLength = if (cursor.isNull(6)) content.length else cursor.getInt(6)
            Note(
                path = cursor.getString(0) ?: path,
                sha = cursor.getString(1) ?: "",
                title = cursor.getString(2) ?: path,
                noteId = cursor.getString(3),
                tags = splitList(cursor.getString(4)),
                content = content.take(MAX_CONTENT_CHARS),
                outgoingIds = splitList(cursor.getString(7)),
                outgoingFiles = splitList(cursor.getString(8)),
                contentTruncated = totalLength > MAX_CONTENT_CHARS
            )
        }
    }

    fun summaryByPath(path: String): NoteSummary? =
        querySummaries("path = ?", arrayOf(path)).firstOrNull()

    fun summaryById(noteId: String): NoteSummary? =
        querySummaries("note_id = ?", arrayOf(noteId)).firstOrNull()

    /** Notas que enlazan a [note] por id: o por file:. Solo metadatos. */
    fun backlinks(note: Note): List<NoteSummary> {
        return allSummaries().filter { other ->
            other.path != note.path && (
                (note.noteId != null && note.noteId in other.outgoingIds) ||
                    other.outgoingFiles.any {
                        OrgParser.resolveFileLink(other.path, it) == note.path
                    }
                )
        }
    }

    fun clearAll() = synchronized(lock) {
        writableDatabase.delete("notes", null, null)
        Unit
    }

    private fun querySummaries(selection: String?, args: Array<String>?): List<NoteSummary> =
        synchronized(lock) {
            val result = mutableListOf<NoteSummary>()
            readableDatabase.query(
                "notes",
                arrayOf("path", "sha", "title", "note_id", "tags",
                    "outgoing_ids", "outgoing_files"),
                selection, args, null, null, "title COLLATE NOCASE ASC"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    result.add(
                        NoteSummary(
                            path = cursor.getString(0) ?: continue,
                            sha = cursor.getString(1) ?: "",
                            title = cursor.getString(2) ?: "",
                            noteId = cursor.getString(3),
                            tags = splitList(cursor.getString(4)),
                            outgoingIds = splitList(cursor.getString(5)),
                            outgoingFiles = splitList(cursor.getString(6))
                        )
                    )
                }
            }
            result
        }

    private fun splitList(value: String?): List<String> =
        value?.split(SEP)?.filter { it.isNotEmpty() } ?: emptyList()

    companion object {
        private const val DB_NAME = "orgnotes.db"
        private const val DB_VERSION = 1
        private const val SEP = "\u0001"
        /** Tope de contenido que se carga para leer una nota (~300 000 caracteres). */
        const val MAX_CONTENT_CHARS = 300_000
    }
}
