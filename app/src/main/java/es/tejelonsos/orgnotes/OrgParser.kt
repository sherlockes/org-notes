package es.tejelonsos.orgnotes

/** Metadatos extraídos de una nota Org-Roam. */
data class OrgMeta(
    val title: String,
    val noteId: String?,
    val tags: List<String>,
    val outgoingIds: List<String>,
    val outgoingFiles: List<String>
)

/**
 * Extracción de metadatos Org-Roam sin dependencias: título, :ID: del
 * cajón PROPERTIES, #+filetags: y enlaces salientes [[id:...]] / [[file:...]].
 */
object OrgParser {

    private val TITLE_REGEX = Regex("""(?im)^#\+title:\s*(.+?)\s*$""")
    private val FILETAGS_REGEX = Regex("""(?im)^#\+filetags:\s*(.+?)\s*$""")
    private val ID_REGEX = Regex("""(?im)^\s*:ID:\s*(\S+)\s*$""")
    private val ID_LINK_REGEX = Regex("""\[\[id:([^\]\[]+)\](?:\[[^\]]*\])?\]""")
    private val FILE_LINK_REGEX = Regex("""\[\[file:([^\]\[]+)\](?:\[[^\]]*\])?\]""")

    fun parse(path: String, content: String): OrgMeta {
        val title = TITLE_REGEX.find(content)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: path.substringAfterLast('/').removeSuffix(".org")
                .replace('_', ' ').replace('-', ' ')
        val tags = FILETAGS_REGEX.find(content)?.groupValues?.get(1)
            ?.split(':', ' ', '\t')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()
        return OrgMeta(
            title = title,
            noteId = ID_REGEX.find(content)?.groupValues?.get(1)?.trim(),
            tags = tags,
            outgoingIds = ID_LINK_REGEX.findAll(content)
                .map { it.groupValues[1].trim() }.distinct().toList(),
            outgoingFiles = FILE_LINK_REGEX.findAll(content)
                .map { it.groupValues[1].trim() }.distinct().toList()
        )
    }

    /** Resuelve un enlace file: relativo a la carpeta de la nota origen. */
    fun resolveFileLink(fromPath: String, target: String): String {
        val clean = target.substringBefore("::").trim()
        if (clean.startsWith("/")) return clean.trimStart('/')
        val dir = fromPath.substringBeforeLast('/', "")
        val parts = mutableListOf<String>()
        val joined = if (dir.isEmpty()) clean else "$dir/$clean"
        for (part in joined.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(part)
            }
        }
        return parts.joinToString("/")
    }
}
