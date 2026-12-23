package tw.inkpocket.s4

/**
 * Edit only family declarations. Re-serializing an XHTML DOM can change namespaces,
 * character entities and links, so all other ranges are copied verbatim.
 */
internal object EpubStyles {
    private val tag = Regex("""<([\w.-]+:)?([\w-]+)""")
    private val attr = Regex("""([^\s=/>]+)\s*=\s*(['"])""")
    private val htmlComment = Regex("""(?s)<!--.*?-->""")
    private val closeRaw = Regex("""</(?:[\w.-]+:)?(style|script)\s*>""", RegexOption.IGNORE_CASE)

    fun markup(text: String): String {
        if (!text.contains("font", true)) return text
        val out = StringBuilder()
        var from = 0
        var pos = 0
        fun rewrite(start: Int, end: Int, inline: Boolean) {
            val raw = text.substring(start, end)
            val clean = css(raw, inline)
            if (raw != clean) {
                out.append(text, from, start).append(clean)
                from = end
            }
        }
        while (true) {
            val start = text.indexOf('<', pos)
            if (start < 0) break
            pos = start + 1
            if (text.startsWith("<!--", start)) {
                pos = htmlComment.matchAt(text, start)?.range?.last?.plus(1) ?: break
                continue
            }
            if (text.startsWith("<![CDATA[", start)) {
                pos = text.indexOf("]]>", start + 9).takeIf { it >= 0 }?.plus(3) ?: break
                continue
            }
            val match = tag.matchAt(text, start) ?: continue
            val name = match.groupValues[2].lowercase()
            pos = match.range.last + 1
            while (pos < text.length && text[pos] != '>') {
                if (text[pos].isWhitespace() || text[pos] == '/') { pos++; continue }
                val field = attr.matchAt(text, pos)
                if (field == null) {
                    while (pos < text.length && !text[pos].isWhitespace() && text[pos] != '>') pos++
                    continue
                }
                val value = field.range.last + 1
                val end = text.indexOf(text[value - 1], value)
                require(end >= 0)
                if (field.groupValues[1].equals("style", true)) rewrite(value, end, true)
                pos = end + 1
            }
            if (pos >= text.length) break
            if ((name == "style" || name == "script") && text[pos - 1] != '/') {
                val close = closeRaw.find(text, pos + 1) ?: break
                if (name == "style") rewrite(pos + 1, close.range.first, false)
                pos = close.range.last + 1
            }
        }
        return if (from == 0) text else out.append(text, from, text.length).toString()
    }

    private val size = Regex("""(?i)(?:^|\s)((?:\d*\.?\d+)(?:%|[a-z]+)|(?:xx?-)?(?:small|large)|medium|smaller|larger)(?:\s*/\s*(\S+))?\s+\S""")
    private val priority = Regex("""(?i)!\s*important\s*$""")

    // Keep typography from common font shorthand forms, including the line height.
    private fun expand(value: String): String? {
        val m = size.find(value) ?: return null
        val important = if (priority.containsMatchIn(value)) " !important" else ""
        val props = mutableListOf("font-size:" + m.groupValues[1])
        m.groups[2]?.let { props.add("line-height:" + it.value) }
        for (word in value.substring(0, m.range.first).trim().lowercase().split(Regex("""\s+"""))) {
            when (word) {
                "", "normal" -> Unit
                "italic", "oblique" -> props.add("font-style:$word")
                "small-caps" -> props.add("font-variant:$word")
                "bold", "bolder", "lighter" -> props.add("font-weight:$word")
                else -> if (word.toIntOrNull() in 1..1000) props.add("font-weight:$word") else return null
            }
        }
        return props.joinToString(";") { it + important }
    }

    private val property = Regex("""(?i)(?:-epub-|-webkit-)?font(-family)?\s*:""")
    private val entity = Regex("""&(?:#\d+|#x[\da-fA-F]+|\w+);""")
    fun css(text: String, inline: Boolean = false): String {
        if (!text.contains("font", true)) return text
        val out = StringBuilder()
        var from = 0
        var pos = 0
        var start = 0
        var depth = if (inline) 1 else 0
        var face = -1
        var parens = 0
        var quote = ' '
        while (pos <= text.length) {
            val c = text.getOrNull(pos) ?: ';'
            when {
                c == '\\' -> pos++
                quote != ' ' -> if (c == quote) quote = ' '
                c == '"' || c == '\'' -> quote = c
                c == '/' && text.startsWith("/*", pos) -> {
                    val end = text.indexOf("*/", pos + 2)
                    if (end < 0) break
                    if (start == pos) start = end + 2
                    pos = end + 1
                }
                c == '&' && inline -> entity.matchAt(text, pos)?.let { pos = it.range.last }
                c == '(' -> parens++
                c == ')' -> parens = (parens - 1).coerceAtLeast(0)
                parens > 0 -> Unit
                c.isWhitespace() && pos == start -> start++
                c == '{' -> {
                    depth++
                    if (text.startsWith("@font-face", start, true)) face = depth
                    start = pos + 1
                }
                c == ';' || c == '}' -> {
                    if (depth > 0 && face < 0 && start < pos) {
                        val prop = property.matchAt(text, start)
                        if (prop != null) {
                            val replacement = if (prop.groups[1] != null) ""
                                else expand(text.substring(prop.range.last + 1, pos).trim())
                            if (replacement != null) {
                                out.append(text, from, start).append(replacement)
                                from = if (replacement.isEmpty() && pos < text.length && c == ';') pos + 1 else pos
                            }
                        }
                    }
                    if (c == '}') {
                        if (depth == face) face = -1
                        depth = (depth - 1).coerceAtLeast(0)
                    }
                    start = pos + 1
                }
            }
            pos++
        }
        return if (from == 0) text else out.append(text, from, text.length).toString()
    }
}
