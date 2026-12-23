package tw.inkpocket.s4

import org.junit.Assert.*
import org.junit.Test
import tw.inkpocket.search.*
import java.io.File

class ZhuyinTest {
    private val keyboard = Zhuyin().apply { attach(index) }
    companion object {
        val index = Zhuyin.read(File("../search/assets/zhuyin.tsv").inputStream())
    }

    @Test fun traditionalReadingsAndTones() {
        assertEquals(41, keys.joinToString("").toSet().size)
        for ((reading, char) in listOf("ㄋㄧˊ" to "倪", "ㄎㄨㄤˉ" to "匡", "ㄐㄧㄡˇ" to "九",
            "ㄉㄨㄥ" to "東", "ㄖˋ" to "日", "ㄇㄚ˙" to "嗎", "ㄕㄨ" to "書", "ㄌㄨㄥˊ" to "龍")) {
            keyboard.clear()
            reading.forEach(keyboard::type)
            assertTrue(reading, keyboard.choices.take(PAGE_SIZE).contains(char))
        }
    }

    @Test fun pagingAndCorrections() = with(keyboard) {
        type('ˇ')
        assertTrue(reading.isEmpty())
        "ㄋㄧˊ".forEach(::type)
        val first = candidate(0)
        turn(1)
        assertNotEquals(first, candidate(0))
        turn(100)
        assertEquals(pages - 1, page)
        type('ˇ')
        assertEquals(0, page)
        assertEquals("ㄋㄧˇ", reading)
        assertEquals("你", candidate(0))
        erase()
        assertEquals("ㄋㄧ", reading)
        clear()
        assertNull(candidate(0))
    }

    @Test fun delayedDictionaryAndSupplementaryCharacters() {
        val engine = Zhuyin()
        engine.type('ㄅ')
        engine.attach(mapOf("ㄅ" to "𨀕八"))
        assertEquals("𨀕", engine.candidate(0))
        assertEquals("八", engine.candidate(1))
    }
}
