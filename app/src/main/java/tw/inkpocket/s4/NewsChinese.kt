package tw.inkpocket.s4

import openccjava.OpenCC
import openccjava.OpenccConfig
import java.util.BitSet

/** Only called on background threads, before storing news or building a filter. */
internal object NewsChinese {
    // Avoid loading the full engine for Traditional feeds. A shared form such
    // as 台, 里 or 后 alone is not evidence of Simplified input.
    private val simplified by lazy {
        val keys = BitSet()
        val dictionary = checkNotNull(OpenCC::class.java.getResourceAsStream("/dicts/STCharacters.txt"))
        dictionary.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                if ('\t' !in line || line.startsWith('#')) return@forEach
                val key = line.substringBefore('\t')
                if (key.isNotEmpty() && key !in line.substringAfter('\t').split(' ')) {
                    keys.set(key.codePointAt(0))
                }
            }
        }
        keys
    }

    private fun needsConversion(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (cp >= 0x3400 && simplified[cp]) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private val boundary = Regex("""https?://[^\s，。！？、；「」]+|[\r\n]+""", RegexOption.IGNORE_CASE)

    fun convert(text: String): String {
        if (!needsConversion(text)) return text
        return buildString(text.length) {
            fun appendProse(start: Int, end: Int) {
                val part = text.substring(start, end)
                append(if (needsConversion(part)) OpenCC.convert(part, OpenccConfig.S2TW) else part)
            }
            var start = 0
            for (match in boundary.findAll(text)) {
                appendProse(start, match.range.first)
                append(match.value)
                start = match.range.last + 1
            }
            appendProse(start, text.length)
        }
    }
}

internal fun ParsedFeed.traditionalNews() = copy(
    title = NewsChinese.convert(title),
    entries = entries.map { article ->
        article.copy(title = NewsChinese.convert(article.title), text = NewsChinese.convert(article.text))
    }
)
