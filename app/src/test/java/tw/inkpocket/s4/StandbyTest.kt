package tw.inkpocket.s4

import org.junit.Assert.*
import org.junit.Test

class StandbyTest {
    private val book = Book("source", "[小說]-書名-作者.txt", "content://test", "內嵌書名", "", "text/plain",
        9, 9, lastOpenedAt = 4).indexed()
    private val data = HomeData(latest = book, feeds = listOf(Feed("feed", AUDIO, "頻道", "https://example.invalid")))
    @Test fun pausedAndStoppedUseReading() {
        val read = StandbyCard.Reading("書名", "作者", book)
        assertEquals(read, standbyCard(data, false, "feed/item", "已暫停", null))
        assertEquals(read, standbyCard(data, false, "radio:station", "電台", null))
        assertEquals(read, standbyCard(data, false, null, null, null))
    }
    @Test fun playingWinsOverReading() {
        assertEquals(StandbyCard.Podcast("頻道", "這一集"), standbyCard(data, true, "feed/item", "這一集", null))
        assertEquals(StandbyCard.Podcast("頻道備用名", "節目"), standbyCard(data, true, "other/id", "節目", "頻道備用名"))
        assertEquals(StandbyCard.Radio("九零年代"), standbyCard(data, true, "radio:90", "九零年代", null))
    }
    @Test fun unopenedDoesNotPretendToBeCurrent() {
        val empty = StandbyCard.Reading("墨間", "", null)
        assertEquals(empty, standbyCard(HomeData(), false, null, null, null))
        assertEquals(empty, standbyCard(data.copy(latest=book.copy(lastOpenedAt=0)), false, null, null, null))
    }
}
