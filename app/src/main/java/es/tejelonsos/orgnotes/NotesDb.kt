package es.tejelonsos.orgnotes

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Nota en caché local. */
data class Note(
    val path: String,
    val sha: String,
    val title: String,
    val noteId: String?,
    val tags: List<String>,
    val content: String,
    val outgoingIds: List<String>,
    val outgoingFiles: List<String>
)

/**
 * Caché local SQLite de las notas sincronizadas: permite trabajar offline
 * (lista, búsqueda, lectura y backlinks sin red).
 */
class NotesDb(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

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
    fun shaByPath(): Map<String, String> {
        val result = mutableMapOf<String, String>()
        readableDatabase.query("notes", arrayOf("path", "sha"), null, null, null, null, null)
            .use { cursor ->
                while (cursor.moveToNext()) {
                    result[cursor.getString(0)] = cursor.getString(1)
                }
            }
        return result
    }

    fun upsert(note: Note) {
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
    }

    fun deletePaths(paths: Collection<String>) {
        if (paths.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (path in paths) db.delete("notes", "path = ?", arrayOf(path))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun allNotes(): List<Note> = queryNotes(null, null)

    /** Búsqueda por título, etiquetas, ruta y contenido (sin distinguir mayúsculas). */
    fun search(query: String): List<Note> {
        val q = query.trim()
        if (q.isEmpty()) return allNotes()
        val like = "%${q.replace("%", "\\%").replace("_", "\\_")}%"
        return queryNotes(
            "title LIKE ? ESCAPE '\\' OR tags LIKE ? ESCAPE '\\' " +
                "OR path LIKE ? ESCAPE '\\' OR content LIKE ? ESCAPE '\\'",
            arrayOf(like, like, like, like)
        )
    }

    fun noteByPath(path: String): Note? =
        queryNotes("path = ?", arrayOf(path)).firstOrNull()

    fun noteById(noteId: String): Note? =
        queryNotes("note_id = ?", arrayOf(noteId)).firstOrNull()

    /** Notas que enlazan a [note] por id: o por file:. */
    fun backlinks(note: Note): List<Note> {
        return allNotes().filter { other ->
            other.path != note.path && (
                (note.noteId != null && note.noteId in other.outgoingIds) ||
                    other.outgoingFiles.any {
                        OrgParser.resolveFileLink(other.path, it) == note.path
                    }
                )
        }
    }

    fun clearAll() {
        writableDatabase.delete("notes", null, null)
    }

    private fun queryNotes(selection: String?, args: Array<String>?): List<Note> {
        val result = mutableListOf<Note>()
        readableDatabase.query(
            "notes",
            arrayOf("path", "sha", "title", "note_id", "tags", "content",
                "outgoing_ids", "outgoing_files"),
            selection, args, null, null, "title COLLATE NOCASE ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    Note(
                        path = cursor.getString(0),
                        sha = cursor.getString(1),
                        title = cursor.getString(2),
                        noteId = cursor.getString(3),
                        tags = splitList(cursor.getString(4)),
                        content = cursor.getString(5),
                        outgoingIds = splitList(cursor.getString(6)),
                        outgoingFiles = splitList(cursor.getString(7))
                    )
                )
            }
        }
        return result
    }

    private fun splitList(value: String?): List<String> =
        value?.split(SEP)?.filter { it.isNotEmpty() } ?: emptyList()

    companion object {
        private const val DB_NAME = "orgnotes.db"
        private const val DB_VERSION = 1
        private const val SEP = "\u0001"
    }
}
