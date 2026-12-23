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
    LINK_ROAM, LINK_WEB, BLOCK, QUOTE
}

data class OrgSegment(
    val text: String,
    val style: OrgStyle = OrgStyle.PLAIN,
    val linkTarget: String? = null,
    val headingLevel: Int = 0
)

object OrgRenderer {
    const val MAX_INLINE_LINE = 4000

    private val BEGIN_BLOCK_REGEX =
        Regex("""^#\+BEGIN_([A-Za-z]+)(?:\s|$)""", RegexOption.IGNORE_CASE)
    private val END_BLOCK_REGEX =
        Regex("""^#\+END_[A-Za-z]+\s*$""", RegexOption.IGNORE_CASE)
    private val HEADING_REGEX = Regex("""^(\*+)\s+(.*)$""")

    // Grupos: 1=indentación, 2=checkbox opcional, 3=contenido.
    private val LIST_REGEX =
        Regex("""^(\s*)(?:[-+*]|\d+[.)])\s+(\[[ xX]\])?\s*(.*)$""")
    private val INLINE_REGEX = Regex(
        """\[\[[^\]]+\](?:\[[^\]]*\])?\]|\*[^*\n]+\*|/[^/\n]+/|~[^~\n]+~|=[^=\n]+=|_[^_\n]+_"""
    )
    private val LINK_ONLY_REGEX = Regex("""\[\[([^\]]+)\](?:\[([^\]]*)\])?\]""")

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
                    if (text.isNotEmpty()) {
                        out.add(
                            OrgSegment(
                                text + "\n",
                                if (kind.equals("quote", true)) OrgStyle.QUOTE
                                else OrgStyle.BLOCK
                            )
                        )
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
                        out.add(OrgSegment(text + "\n", OrgStyle.BLOCK))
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
                            val segs = inline(heading.groupValues[2].trim())
                            // headingLevel convive con el estilo inline
                            // (negrita, enlace…) dentro del encabezado.
                            out.addAll(segs.map { it.copy(headingLevel = level) })
                            out.add(OrgSegment("\n", style, headingLevel = level))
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
                            out.addAll(inline(listItem.groupValues[3]))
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
            out.last().linkTarget == null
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
                    sb.append(cleaned).append("\n")
                }
            }
        }
        return sb.toString().trim()
    }
}
