package es.tejelonsos.orgnotes

/**
 * Render Org -> segmentos puros (sin Android), para poder probarlo en JVM.
 *
 * Causa del bug v<=0.4.1: LIST_REGEX tiene 3 grupos (indentación, checkbox,
 * contenido) pero el lector leía groupValues[3] como checkbox y [4] como
 * contenido. Cualquier nota con una lista lanzaba IndexOutOfBoundsException
 * ("No group 4") y el lector caía al fallback de texto Org en crudo.
 */
enum class OrgStyle {
    PLAIN, HEADING1, HEADING2, HEADING3, HEADING4,
    BOLD, ITALIC, CODE_INLINE, UNDERLINE,
    LINK_ROAM, LINK_WEB, LINK_WEB_EXT, BLOCK, QUOTE, TABLE, TAG, TOC
}

data class TocEntry(val title: String, val level: Int, val anchorIndex: Int)

data class OrgSegment(
    val text: String,
    val style: OrgStyle = OrgStyle.PLAIN,
    val linkTarget: String? = null,
    val headingLevel: Int = 0,
    val tags: List<String> = emptyList(),
    val tocEntries: List<TocEntry> = emptyList(),
    val anchorIndex: Int = -1,
    /** Cabecera del bloque de código («BASH», «EJEMPLO»…), si lo es. */
    val blockLabel: String? = null
)

object OrgRenderer {
    const val MAX_INLINE_LINE = 4000

    // Grupos: 1=tipo de bloque, 2=lenguaje opcional (#+begin_src bash).
    private val BEGIN_BLOCK_REGEX =
        Regex("""^#\+BEGIN_([A-Za-z]+)(?:\s+([A-Za-z0-9_+.#-]+))?""",
            RegexOption.IGNORE_CASE)
    private val END_BLOCK_REGEX =
        Regex("""^#\+END_[A-Za-z]+\s*$""", RegexOption.IGNORE_CASE)
    private val HEADING_REGEX = Regex("""^(\*+)\s+(.*)$""")

    // Grupos: 1=indentación, 2=checkbox opcional, 3=contenido.
    private val LIST_REGEX =
        Regex("""^(\s*)(?:[-+*]|\d+[.)])\s+(\[[ xX]\])?\s*(.*)$""")
    // **negrita** estilo Markdown antes que *negrita* Org: notas como
    // quizs_evo usan «- **Función:** …» y con solo la forma Org quedaba
    // un asterisco literal a cada lado del texto en negrita.
    private val INLINE_REGEX = Regex(
        """\[\[[^\]]+\](?:\[[^\]]*\])?\]|\*\*[^*\n]+\*\*|\*[^*\n]+\*|/[^/\n]+/|~[^~\n]+~|=[^=\n]+=|_[^_\n]+_"""
    )
    private val LINK_ONLY_REGEX = Regex("""\[\[([^\]]+)\](?:\[([^\]]*)\])?\]""")
    // Etiquetas Org al final: «Título :tag1:tag2:» (como _strip_heading_tags).
    private val TAGS_REGEX = Regex("""\s+:([A-Za-z0-9_@#:]+):\s*$""")
    private val TOC_REGEX = Regex("""^#\+toc:(.*)$""", RegexOption.IGNORE_CASE)

    /** Separa texto y etiquetas finales; sin etiquetas devuelve la lista vacía. */
    fun splitTags(text: String): Pair<String, List<String>> {
        val m = TAGS_REGEX.find(text) ?: return text to emptyList()
        val tags = m.groupValues[1].split(':').filter { it.isNotBlank() }
        if (tags.isEmpty()) return text to emptyList()
        return text.substring(0, m.range.first).trimEnd() to tags
    }

    /** Nivel máximo del #+TOC (como _parse_toc_directive): 0 suprime. */
    fun tocMaxLevel(trimmed: String): Int? {
        val m = TOC_REGEX.find(trimmed) ?: return null
        val rest = m.groupValues[1].trim()
        if (rest.isEmpty()) return 6
        val h = Regex("""^headlines(?:\s+(\d+))?(?:\s+.*)?$""", RegexOption.IGNORE_CASE)
            .find(rest) ?: return 0
        return h.groupValues[1].toIntOrNull() ?: 6
    }

    private fun plainTitle(text: String): String =
        LINK_ONLY_REGEX.replace(splitTags(text).first) { m ->
            m.groupValues[2].ifBlank { m.groupValues[1] }
        }.replace(Regex("""[*~/=_]"""), "").trim()

    /** Encabezados reales de la nota (fuera de cajones y bloques), en orden. */
    fun headings(content: String): List<TocEntry> {
        val out = mutableListOf<TocEntry>()
        var inDrawer = false
        var inBlock = false
        for (raw in content.lines()) {
            val trimmed = raw.trim()
            when {
                trimmed.equals(":PROPERTIES:", true) ||
                    trimmed.equals(":LOGBOOK:", true) -> inDrawer = true
                trimmed.equals(":END:", true) && inDrawer -> inDrawer = false
                inDrawer -> Unit
                BEGIN_BLOCK_REGEX.find(trimmed) != null -> inBlock = true
                inBlock && END_BLOCK_REGEX.matches(trimmed) -> inBlock = false
                inBlock -> Unit
                else -> {
                    val h = HEADING_REGEX.find(raw)
                    if (h != null && !Regex("""^-+$""").matches(h.groupValues[2].trim())) {
                        out.add(TocEntry(plainTitle(h.groupValues[2].trim()),
                            h.groupValues[1].length, out.size))
                    }
                }
            }
        }
        return out
    }

    fun isOrgLinkTarget(target: String): Boolean {
        if (target.isBlank() || target.contains(' ')) return false
        val lower = target.lowercase()
        return lower.startsWith("id:") || lower.startsWith("file:") ||
            lower.startsWith("https://") || lower.startsWith("http://") ||
            lower.startsWith("mailto:") || lower.endsWith(".org") ||
            lower.contains(".org::")
    }

    fun render(content: String): List<OrgSegment> {
        val out = mutableListOf<OrgSegment>()
        val lines = content.lines()
        val allHeadings = headings(content)
        var headingIndex = 0
        var i = 0
        var inDrawer = false
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            val begin = BEGIN_BLOCK_REGEX.find(trimmed)
            when {
                trimmed.equals(":PROPERTIES:", true) ||
                    trimmed.equals(":LOGBOOK:", true) -> inDrawer = true
                trimmed.equals(":END:", true) && inDrawer -> inDrawer = false
                inDrawer -> Unit
                begin != null -> {
                    val kind = begin.groupValues[1]
                    val block = mutableListOf<String>()
                    i++
                    while (i < lines.size &&
                        !END_BLOCK_REGEX.matches(lines[i].trim())
                    ) {
                        block.add(lines[i])
                        i++
                    }
                    val text = block.joinToString("\n")
                    if (kind.equals("quote", true)) {
                        if (text.isNotBlank()) {
                            out.add(OrgSegment(text, OrgStyle.QUOTE))
                        }
                    } else {
                        // Cabecera como la PWA: lenguaje en mayúsculas
                        // (src sin lenguaje = TEXT; example = EJEMPLO).
                        val label = when {
                            kind.equals("src", true) ->
                                (begin.groupValues[2].ifBlank { "text" })
                                    .uppercase()
                            kind.equals("example", true) -> "EJEMPLO"
                            else -> kind.uppercase()
                        }
                        out.add(OrgSegment(text, OrgStyle.BLOCK,
                            blockLabel = label))
                    }
                }
                tocMaxLevel(trimmed) != null -> {
                    val maxLevel = tocMaxLevel(trimmed)!!
                    val entries = allHeadings.filter { it.level <= maxLevel }
                    if (maxLevel > 0 && entries.isNotEmpty()) {
                        out.add(OrgSegment("", OrgStyle.TOC, tocEntries = entries))
                    }
                }
                trimmed.startsWith("#+") -> Unit
                trimmed.startsWith("|") -> {
                    val table = mutableListOf<String>()
                    while (i < lines.size && lines[i].trim().startsWith("|")) {
                        table.add(lines[i].trim())
                        i++
                    }
                    i--
                    val text = table.joinToString("\n")
                    if (text.isNotEmpty()) {
                        out.add(OrgSegment(text, OrgStyle.TABLE))
                    }
                }
                else -> {
                    val heading =
                        if (line.length <= MAX_INLINE_LINE) HEADING_REGEX.find(line) else null
                    val listItem =
                        if (line.length <= MAX_INLINE_LINE) LIST_REGEX.find(line) else null
                    when {
                        heading != null -> {
                            val level = heading.groupValues[1].length
                            val style = when (level) {
                                1 -> OrgStyle.HEADING1
                                2 -> OrgStyle.HEADING2
                                3 -> OrgStyle.HEADING3
                                else -> OrgStyle.HEADING4
                            }
                            val rawTitle = heading.groupValues[2].trim()
                            if (Regex("""^-+$""").matches(rawTitle)) {
                                // Separador «* ------» como en la PWA: se omite.
                            } else {
                                val (cleanTitle, tags) = splitTags(rawTitle)
                                val segs = inline(cleanTitle)
                                val anchor = headingIndex++
                                out.addAll(segs.mapIndexed { idx, seg ->
                                    seg.copy(
                                        headingLevel = level,
                                        tags = if (idx == 0) tags else emptyList(),
                                        anchorIndex = if (idx == 0) anchor else -1
                                    )
                                })
                                if (segs.isEmpty()) {
                                    out.add(OrgSegment("", style, headingLevel = level,
                                        tags = tags, anchorIndex = anchor))
                                }
                                out.add(OrgSegment("\n", style, headingLevel = level))
                            }
                        }
                        listItem != null -> {
                            val indent = (listItem.groupValues[1].length / 2)
                                .coerceAtMost(12)
                            val checkbox = listItem.groupValues[2]
                            val marker = when {
                                checkbox.equals("[X]", true) -> "☑ "
                                checkbox == "[ ]" -> "☐ "
                                else -> "• "
                            }
                            out.add(OrgSegment("  ".repeat(indent) + marker))
                            val (itemText, itemTags) = splitTags(listItem.groupValues[3])
                            out.addAll(inline(itemText))
                            for (tag in itemTags) {
                                out.add(OrgSegment("  #$tag ", OrgStyle.TAG))
                            }
                            out.add(OrgSegment("\n"))
                        }
                        trimmed.isEmpty() -> out.add(OrgSegment("\n"))
                        else -> {
                            out.addAll(inline(line))
                            out.add(OrgSegment("\n"))
                        }
                    }
                }
            }
            i++
        }
        // Recorta saltos finales.
        while (out.isNotEmpty() && out.last().text.isBlank() &&
            out.last().linkTarget == null &&
            out.last().style != OrgStyle.BLOCK &&
            out.last().style != OrgStyle.TABLE
        ) {
            val last = out.removeAt(out.lastIndex)
            val trimmedText = last.text.trimEnd()
            if (trimmedText.isNotEmpty()) {
                out.add(last.copy(text = trimmedText))
                break
            }
        }
        return out
    }

    fun inline(text: String): List<OrgSegment> {
        if (text.length > MAX_INLINE_LINE) return listOf(OrgSegment(text))
        val out = mutableListOf<OrgSegment>()
        var index = 0
        for (match in INLINE_REGEX.findAll(text)) {
            if (match.range.first > index) {
                out.add(OrgSegment(text.substring(index, match.range.first)))
            }
            val token = match.value
            when {
                token.startsWith("[[") -> {
                    val inner = token.removePrefix("[[").removeSuffix("]]")
                    val target = inner.substringBefore("][").trim()
                    val label = inner.substringAfter("][", target).trim()
                        .ifBlank { target }
                    if (isOrgLinkTarget(target)) {
                        val roam = target.startsWith("id:") ||
                            target.startsWith("file:")
                        out.add(
                            OrgSegment(
                                label,
                                if (roam) OrgStyle.LINK_ROAM else OrgStyle.LINK_WEB,
                                target
                            )
                        )
                        if (!roam && (target.startsWith("http://", true) ||
                                target.startsWith("https://", true))
                        ) {
                            // .ext-icon de la PWA: ↗ pequeño tras el enlace web.
                            out.add(OrgSegment(" ↗", OrgStyle.LINK_WEB_EXT, target))
                        }
                    } else {
                        // Sintaxis de shell [[ -f x ]]: tal cual.
                        out.add(OrgSegment(token))
                    }
                }
                token.startsWith("*") ->
                    out.add(OrgSegment(token.trim('*'), OrgStyle.BOLD))
                token.startsWith("/") ->
                    out.add(OrgSegment(token.trim('/'), OrgStyle.ITALIC))
                token.startsWith("~") || token.startsWith("=") ->
                    out.add(OrgSegment(token.trim('~', '='), OrgStyle.CODE_INLINE))
                token.startsWith("_") ->
                    out.add(OrgSegment(token.trim('_'), OrgStyle.UNDERLINE))
                else -> out.add(OrgSegment(token))
            }
            index = match.range.last + 1
        }
        if (index < text.length) out.add(OrgSegment(text.substring(index)))
        return out
    }

    /**
     * Fallback legible si el render fallara alguna vez: nunca Org en crudo.
     * Oculta cajones y keywords y deja los enlaces por su etiqueta.
     */
    fun plainFallback(content: String): String {
        val sb = StringBuilder()
        var inDrawer = false
        for (raw in content.lines()) {
            val trimmed = raw.trim()
            when {
                trimmed.equals(":PROPERTIES:", true) ||
                    trimmed.equals(":LOGBOOK:", true) -> inDrawer = true
                trimmed.equals(":END:", true) && inDrawer -> inDrawer = false
                inDrawer -> Unit
                trimmed.startsWith("#+") -> Unit
                else -> {
                    val cleaned = LINK_ONLY_REGEX.replace(raw) { m ->
                        val target = m.groupValues[1].trim()
                        val label = m.groupValues[2].trim()
                        if (isOrgLinkTarget(target)) label.ifBlank { target }
                        else m.value
                    }
                    sb.append(splitTags(cleaned).first).append("\n")
                }
            }
        }
        return sb.toString().trim()
    }
}
