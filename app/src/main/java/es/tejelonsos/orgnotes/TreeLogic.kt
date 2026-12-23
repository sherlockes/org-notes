package es.tejelonsos.orgnotes

/** Nota mínima para la vista árbol, sin Android: lógica pura y probable. */
data class TreeNoteInfo(
    val path: String,
    val title: String,
    val noteId: String?,
    val outgoingIds: List<String>,
    val outgoingFiles: List<String>
)

/**
 * Lógica de la vista árbol móvil de la PWA (tree.js): cadena de navegación
 * desde la raíz, enlaces salientes de la nota activa y notas huérfanas
 * (sin enlaces entrantes desde otras notas, excluyendo la raíz).
 *
 * A diferencia de la PWA, que solo resuelve enlaces [[id:...]], aquí
 * también cuentan los [[file:...]] ya indexados en la caché local.
 */
object TreeLogic {

    /** Enlaces salientes resueltos a rutas existentes, sin duplicados. */
    fun outgoingPaths(note: TreeNoteInfo, notes: List<TreeNoteInfo>): List<String> {
        val byId = HashMap<String, String>()
        val paths = HashSet<String>()
        for (n in notes) {
            paths.add(n.path)
            val id = n.noteId?.takeIf { it.isNotBlank() }
            if (id != null && id !in byId) byId[id] = n.path
        }
        val result = mutableListOf<String>()
        for (id in note.outgoingIds) {
            val target = byId[id.trim()] ?: continue
            if (target !in result) result.add(target)
        }
        for (file in note.outgoingFiles) {
            val target = OrgParser.resolveFileLink(note.path, file)
            if (target in paths && target !in result) result.add(target)
        }
        return result
    }

    /** Grafo completo ruta -> enlaces salientes resueltos. */
    fun graph(notes: List<TreeNoteInfo>): Map<String, List<String>> =
        notes.associate { it.path to outgoingPaths(it, notes) }

    /**
     * Huérfanas: sin enlaces entrantes desde OTRAS notas (un enlace a sí
     * misma no cuenta), excluyendo la raíz, ordenadas por título como la PWA.
     */
    fun orphans(
        notes: List<TreeNoteInfo>,
        graph: Map<String, List<String>>,
        rootPath: String?
    ): List<TreeNoteInfo> {
        val hasIncoming = HashSet<String>()
        for ((from, targets) in graph) {
            for (target in targets) {
                if (target != from) hasIncoming.add(target)
            }
        }
        return notes
            .filter { it.path != rootPath && it.path !in hasIncoming }
            .sortedBy { it.title.lowercase() }
    }

    /**
     * Raíz del árbol: la nota de inicio configurada si existe; si no, la
     * sugerida por nombre (index/_index/inicio/home/portada); si tampoco,
     * la primera nota de la lista.
     */
    fun rootPath(
        notes: List<TreeNoteInfo>,
        homePath: String?,
        folder: String
    ): String? {
        if (notes.isEmpty()) return null
        val paths = notes.map { it.path }
        if (homePath != null && homePath in paths) return homePath
        return NoteEditing.suggestHomeNote(paths, folder) ?: notes.first().path
    }

    /**
     * Tocar un enlace saliente (selectMobileChild): si ya está en la cadena
     * se vuelve a ese nivel (sin duplicados ni ciclos); si no, se añade.
     */
    fun selectChild(chain: List<String>, childPath: String): List<String> {
        val existing = chain.indexOf(childPath)
        return if (existing >= 0) chain.take(existing + 1)
        else chain + childPath
    }

    /** Tocar una tarjeta de la cadena (backtrackTo): recorta hasta ese nivel. */
    fun backtrack(chain: List<String>, index: Int): List<String> =
        if (index in chain.indices) chain.take(index + 1) else chain

    /**
     * Tras sincronizar: conserva la cadena mientras las notas existan
     * (prefijo válido); si se rompe o queda vacía, vuelve a la raíz.
     */
    fun pruneChain(
        chain: List<String>,
        existingPaths: Set<String>,
        rootPath: String?
    ): List<String> {
        val kept = chain.takeWhile { it in existingPaths }
        return when {
            kept.isNotEmpty() -> kept
            rootPath != null && rootPath in existingPaths -> listOf(rootPath)
            else -> emptyList()
        }
    }

    /** Nota activa: la huérfana seleccionada o la última de la cadena. */
    fun activePath(chain: List<String>, selectedOrphanPath: String?): String? =
        selectedOrphanPath ?: chain.lastOrNull()
}
