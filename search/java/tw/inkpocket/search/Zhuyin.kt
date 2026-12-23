package tw.inkpocket.search

import java.io.InputStream

internal val keys = listOf("ㄅㄉˇˋㄓˊ˙ㄚㄞㄢㄦ", "ㄆㄊㄍㄐㄔㄗㄧㄛㄟㄣ", "ㄇㄋㄎㄑㄕㄘㄨㄜㄠㄤ", "ㄈㄌㄏㄒㄖㄙㄩㄝㄡㄥ")
private const val TONES = "ˉˊˇˋ˙"
internal const val PAGE_SIZE = 10

internal class Zhuyin {
    var reading = ""
        private set
    var page = 0
        private set
    var choices = emptyList<String>()
        private set
    val pages get() = (choices.size + PAGE_SIZE - 1) / PAGE_SIZE
    fun candidate(i: Int) = choices.getOrNull(page * PAGE_SIZE + i)
    fun turn(delta: Int) {
        page = (page + delta).coerceIn(0, maxOf(pages - 1, 0))
    }

    private var index: Map<String, String> = emptyMap()
    fun attach(data: Map<String, String>) {
        index = data
        update(reading)
    }

    fun type(key: Char) {
        val base = reading.trimEnd { it in TONES }
        if (key in TONES) {
            if (base.isNotEmpty()) update(base + key)
        } else if (base.length < 3) {
            update(base + key)
        }
    }

    fun erase() = update(reading.dropLast(1))
    fun clear() = update("")

    private fun update(value: String) {
        reading = value
        page = 0
        val chars = index[value].orEmpty()
        // Supplementary CJK characters occupy two UTF-16 code units.
        choices = buildList {
            var offset = 0
            while (offset < chars.length) {
                val next = chars.offsetByCodePoints(offset, 1)
                add(chars.substring(offset, next))
                offset = next
            }
        }
    }

    companion object {
        fun read(stream: InputStream): Map<String, String> = stream.bufferedReader().useLines { lines ->
            lines.associate { it.substringBefore('\t') to it.substringAfter('\t') }
        }
    }
}
