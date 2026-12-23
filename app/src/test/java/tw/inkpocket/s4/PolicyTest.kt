package tw.inkpocket.s4

import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.time.ZoneId
import java.util.zip.*

class PolicyTest {
    private fun fixture(name: String) = javaClass.getResourceAsStream("/$name")!!.use { it.readBytes() }
    @Test fun policy() {
        assertEquals(60, rainPeak(listOf(0, null, 60, 120)))
        assertNull(rainPeak(listOf(null, -1)))
        assertTrue(shouldRefresh(true, false, false, 100, 0, 100))
        assertFalse(shouldRefresh(true, true, false, 100, null, 100))
        assertFalse(shouldRefresh(false, false, false, 100, null, 100))
        assertFalse(shouldRefresh(true, false, true, 100, 0, 100))
        assertFalse(shouldRefresh(true, false, false, 99, 0, 100))
        assertEquals(0L, seekMs(5000, -15000, 40000))
        assertEquals(40000L, seekMs(20000, 30000, 40000))
        assertNotEquals(entryKey("rss","A1",null,null), entryKey("atom","A1",null,null))
        assertNull(entryKey("rss"," ",null,null))
    }

    @Test fun books() {
        val m = epub { fixture("books/wind.epub").inputStream() }
        assertEquals("風從北邊來", m.title)
        assertEquals("墨間編輯室", m.author)
        assertNull(m.image)
        assertTrue(decodeText(fixture("books/big5.txt")).lines().filter { it.isNotBlank() }.all { it == "中文測試" })
        assertEquals("島嶼慢車", decodeText(fixture("books/wind.txt")).lines().first())
        assertThrows(Exception::class.java) { epub { byteArrayOf(3).inputStream() } }
    }

    @Test fun periods() {
        val raw = fixture("weather.json").decodeToString()
        val w = weather(raw)
        assertEquals(ZoneId.of("Asia/Taipei"), w.zone)
        assertEquals(12, w.periods.single().start.hour)
        assertEquals(60, w.periods.single().peak)
        val at = w.current.toInstant().toEpochMilli()
        assertFalse(w.stale(at, at))
        assertTrue(w.stale(at + HOUR * 24, at))
        assertNull(w.next(at + HOUR * 24))
        val missing = org.json.JSONObject(raw)
        missing.getJSONObject("hourly").put("precipitation_probability", org.json.JSONArray("[null,null,null,null,null,null]"))
        assertNull(weather(missing.toString()).periods.single().peak)
    }

    @Test fun feeds() {
        val rss = parseFeed("rss", fixture("news.xml"))
        val atom = parseFeed("atom", fixture("atom.xml"))
        assertEquals(2, rss.entries.size)
        assertEquals("海岸吹起北風。", rss.entries.first().text)
        assertTrue(rss.entries.last().text.isBlank())
        assertEquals(3, (rss.entries + atom.entries).distinctBy { it.feedId to it.stableId }.size)
        val pod = parseFeed("pod", fixture("podcast.xml"))
        assertTrue(pod.episodes.single().enclosure.endsWith("tone.wav"))
        assertEquals(8044, fixture("tone.wav").size)
    }

    @Test fun rejectMalformed() {
        assertNull(https("http://example.invalid"))
        assertNull(https("file:///tmp"))
        assertThrows(Exception::class.java) { parseFeed("bad", fixture("broken.xml")) }
        assertThrows(Exception::class.java) { parseFeed("bad", "<!DOCTYPE rss><rss><channel/></rss>".toByteArray()) }
        assertThrows(Exception::class.java) { ByteArray(4096).inputStream().limited(2048) }
    }

    @Test fun downloadAtomicity() {
        val dir = java.nio.file.Files.createTempDirectory("episode").toFile()
        val file = File(dir, "tone")
        val sound = fixture("tone.wav")
        assertThrows(SpaceError::class.java) { storeAudio(sound.inputStream(), file, 8044) { 100 } }
        assertThrows(Exception::class.java) { storeAudio(sound.inputStream(), file, 10000) }
        assertTrue(dir.listFiles()!!.isEmpty())
        storeAudio(sound.inputStream(), file, 8044)
        assertArrayEquals(sound, file.readBytes())
        file.delete()
        dir.delete()
    }
}
