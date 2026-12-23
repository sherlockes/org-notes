package es.tejelonsos.orgnotes

import java.text.Normalizer

/**
 * Lógica pura de edición/creación de notas y nota de inicio, sin Android,
 * para poder probarla en local sin token ni dispositivo.
 */
object NoteEditing {

    /** Slug estilo PWA: minúsculas, sin acentos, [a-z0-9] y guiones bajos. */
    fun slugify(title: String): String {
        val normalized = Normalizer.normalize(title.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
        return normalized
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifBlank { "nota" }
    }

    /** Etiquetas desde texto libre: separadas por comas o espacios, sin '#'. */
    fun parseTags(raw: String): List<String> =
        raw.replace(',', ' ')
            .split(Regex("\\s+"))
            .map { it.trim().trim('#', ':') }
            .filter { it.isNotEmpty() }
            .distinct()

    /**
     * Nombre de fichero para una nota nueva: slug.org (como la PWA) y, si
     * ya existe en la carpeta, slug_2.org, slug_3.org…
     */
    fun uniqueFilename(title: String, existingPaths: Collection<String>, folder: String): String {
        val slug = slugify(title)
        val prefix = if (folder.isBlank()) "" else folder.trim('/') + "/"
        val existing = existingPaths.toSet()
        var candidate = "$slug.org"
        var suffix = 2
        while (prefix + candidate in existing) {
            candidate = "${slug}_$suffix.org"
            suffix++
        }
        return candidate
    }

    /** Sanea un nombre de fichero tecleado a mano: sin rutas, con .org. */
    fun sanitizeFilename(raw: String, fallbackTitle: String): String {
        var name = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        if (name.isBlank()) name = slugify(fallbackTitle) + ".org"
        if (!name.endsWith(".org", ignoreCase = true)) name += ".org"
        return name
    }

    /** Plantilla Org-Roam de nota nueva, la misma que genera la PWA. */
    fun newNoteTemplate(title: String, tags: List<String>, id: String, date: String): String {
        val sb = StringBuilder()
        sb.append(":PROPERTIES:\n")
        sb.append(":ID:       ").append(id).append('\n')
        sb.append(":END:\n")
        sb.append("#+title: ").append(title.trim()).append('\n')
        sb.append("#+date: <").append(date).append(">\n")
        if (tags.isNotEmpty()) {
            sb.append("#+filetags: :").append(tags.joinToString(":")).append(":\n")
        }
        sb.append("\n* Introducción\n")
        return sb.toString()
    }

    fun isDirty(original: String, current: String): Boolean = original != current

    /** ¿Es un conflicto de concurrencia (el fichero cambió en GitHub)? */
    fun isConflict(code: Int): Boolean = code == 409 || code == 422

    // ------------------------------------------------------ inserciones editor

    data class EditResult(val text: String, val cursor: Int)

    private fun clamp(text: String, pos: Int): Int = pos.coerceIn(0, text.length)

    /** Encabezado de nivel [level] al principio de la línea del cursor. */
    fun insertHeading(text: String, cursor: Int, level: Int): EditResult {
        val pos = clamp(text, cursor)
        val lineStart = text.lastIndexOf('\n', pos - 1) + 1
        val stars = "*".repeat(level.coerceIn(1, 6)) + " "
        // Si la línea ya es un encabezado, se sustituyen sus estrellas.
        val existing = Regex("^\\*+\\s").find(text.substring(lineStart))
        return if (existing != null) {
            val newText = text.substring(0, lineStart) + stars +
                text.substring(lineStart + existing.value.length)
            EditResult(newText, lineStart + stars.length)
        } else {
            EditResult(
                text.substring(0, lineStart) + stars + text.substring(lineStart),
                pos + stars.length
            )
        }
    }

    /** Envuelve la selección (o inserta marcador) con [marker]: * / ~ = _. */
    fun wrapFormat(text: String, selStart: Int, selEnd: Int, marker: String): EditResult {
        val start = clamp(text, minOf(selStart, selEnd))
        val end = clamp(text, maxOf(selStart, selEnd))
        return if (start == end) {
            val insert = marker + marker
            EditResult(
                text.substring(0, start) + insert + text.substring(start),
                start + marker.length
            )
        } else {
            val selected = text.substring(start, end)
            EditResult(
                text.substring(0, start) + marker + selected + marker + text.substring(end),
                end + marker.length * 2
            )
        }
    }

    /** Inserta [insert] en el cursor, con salto de línea previo si hace falta. */
    fun insertBlock(text: String, cursor: Int, insert: String): EditResult {
        val pos = clamp(text, cursor)
        val prefix = if (pos > 0 && text[pos - 1] != '\n') "\n" else ""
        val newText = text.substring(0, pos) + prefix + insert + text.substring(pos)
        return EditResult(newText, pos + prefix.length + insert.length)
    }

    fun insertTask(text: String, cursor: Int): EditResult =
        insertBlock(text, cursor, "- [ ] ")

    fun insertCodeBlock(text: String, cursor: Int): EditResult {
        val pos = clamp(text, cursor)
        val prefix = if (pos > 0 && text[pos - 1] != '\n') "\n" else ""
        val block = "#+begin_src\n\n#+end_src\n"
        val newText = text.substring(0, pos) + prefix + block + text.substring(pos)
        // Cursor en la línea vacía dentro del bloque.
        return EditResult(newText, pos + prefix.length + "#+begin_src\n".length)
    }

    fun insertToc(text: String, cursor: Int): EditResult =
        insertBlock(text, cursor, "#+TOC: headlines 2\n")

    fun insertOrgLink(text: String, cursor: Int, id: String, title: String): EditResult {
        val safeTitle = title.replace("[", "(").replace("]", ")").trim()
        val link = if (safeTitle.isBlank()) "[[id:$id]]" else "[[id:$id][$safeTitle]]"
        val pos = clamp(text, cursor)
        return EditResult(
            text.substring(0, pos) + link + text.substring(pos),
            pos + link.length
        )
    }

    fun insertWebLink(text: String, cursor: Int, url: String, label: String): EditResult {
        val cleanUrl = url.trim()
        val safeLabel = label.replace("[", "(").replace("]", ")").trim()
        val link = if (safeLabel.isBlank() || safeLabel == cleanUrl) {
            "[[$cleanUrl]]"
        } else {
            "[[$cleanUrl][$safeLabel]]"
        }
        val pos = clamp(text, cursor)
        return EditResult(
            text.substring(0, pos) + link + text.substring(pos),
            pos + link.length
        )
    }

    // ------------------------------------------------------------ nota inicio

    private val HOME_BASENAMES = listOf("_index", "index", "inicio", "home", "portada")

    /**
     * Nota de inicio sugerida (sin imponerla): la primera cuyo nombre de
     * fichero sea _index/index/inicio/home/portada, prefiriendo la de la
     * carpeta configurada y el título coincidente.
     */
    fun suggestHomeNote(paths: Collection<String>, folder: String): String? {
        val prefix = if (folder.isBlank()) "" else folder.trim('/') + "/"
        for (base in HOME_BASENAMES) {
            val inFolder = paths.firstOrNull {
                it.equals(prefix + base + ".org", ignoreCase = true)
            }
            if (inFolder != null) return inFolder
            val anywhere = paths.firstOrNull {
                it.substringAfterLast('/').equals(base + ".org", ignoreCase = true)
            }
            if (anywhere != null) return anywhere
        }
        return null
    }

    /** Clave de preferencias de la nota de inicio, por repo configurado. */
    fun homeNoteKey(owner: String, repo: String, branch: String, folder: String): String =
        "home_note::$owner/$repo@$branch/${folder.trim('/')}"
}
