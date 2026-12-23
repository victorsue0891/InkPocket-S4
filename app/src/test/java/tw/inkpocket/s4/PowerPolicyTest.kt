package tw.inkpocket.s4

import androidx.datastore.preferences.core.*
import org.junit.Test
import org.junit.Assert.*
import java.time.*

class PowerPolicyTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val morning = LocalDateTime.of(2026,12,22,5,5).atZone(zone).toInstant().toEpochMilli()

    @Test fun syncBySource() {
        assertTrue(sourceDue(morning, morning - 600000, HOUR, 0, zone))
        assertFalse(sourceDue(morning, morning - 300000, HOUR, 0, zone))
        assertTrue(sourceDue(morning, null, HOUR, 0, zone))
        assertTrue(sourceDue(morning, morning + 1, HOUR, 0, zone))
        assertFalse(sourceDue(morning, null, HOUR, MODE_READ, zone))
        assertFalse(sourceDue(morning + 2*HOUR, morning, HOUR, MODE_LISTEN, zone))
        assertTrue(sourceDue(morning + 3*HOUR, morning, HOUR, MODE_LISTEN, zone))
        assertFalse(sourceDue(morning + 5*HOUR, morning, 3*HOUR, MODE_LISTEN, zone))
        assertTrue(sourceDue(morning + 6*HOUR, morning, 3*HOUR, MODE_LISTEN, zone))
    }

    @Test fun profileAndPocket() {
        assertTrue(preferencesOf(usageKey to MODE_READ).offlineMode)
        assertTrue(preferencesOf(usageKey to MODE_LISTEN, pocketKey to true).offlineMode)
        assertFalse(preferencesOf(usageKey to MODE_LISTEN).offlineMode)
        assertTrue(HomeData(settings = preferencesOf(usageKey to MODE_READ)).focusHome)
        assertFalse(HomeData().focusHome)
    }

    @Test fun idleDefaultsAndUpgrade() {
        assertEquals(90, DIM_AFTER)
        assertEquals(150, standbySeconds(null))
        assertEquals(60, standbySeconds(null) - DIM_AFTER)
        assertEquals(90, standbySeconds(30))
        assertEquals(150, standbySeconds(60))
        for (choice in listOf(0, 90, 120, 150)) assertEquals(choice, standbySeconds(choice))
    }

    @Test fun adaptiveLight() {
        assertEquals(-1f, lightLevel(.35f, 0, false), .001f)
        assertEquals(.175f, lightLevel(.35f, 0, true), .001f)
        assertEquals(.24f, lightLevel(.35f, 1, false), .001f)
        assertEquals(.06f, lightLevel(.35f, 2, true), .001f)
        assertEquals(.04f, lightLevel(.04f, 2, false), .001f)
    }

    @Test fun midnightWeekAndMonth() {
        val p = mutablePreferencesOf()
        val day = LocalDate.of(2026, 2, 1)
        p.addOpening(day.minusDays(1))
        p.addDuration(day.atStartOfDay(zone).toInstant().minusMillis(1000), 3000L, zone)
        assertEquals(ReadingTotals(2000, 3000, 2, 0), p.totals(day))
        p.addOpening(day)
        p.addOpening(day)
        assertEquals(ReadingTotals(0, 0, 2, 2), p.totals(day.plusDays(1)))
        assertEquals(0, p.totals(day.plusDays(2)).streak)
    }

    @Test fun titles() {
        val b = Book("src", "doc", "uri", "原書名", "", EPUB, 1, 1)
        assertEquals("原書名", b.displayTitle)
        assertEquals(UNKNOWN_AUTHOR, b.displayAuthor)
        val parsed = b.copy(shelfTitle = "書名", shelfAuthor = "作者", lastOpenedAt = 3)
        val card = standbyCard(HomeData(latest = parsed), false, null, null, null) as StandbyCard.Reading
        assertEquals(parsed.displayTitle, card.title)
        assertEquals(parsed.displayAuthor, card.author)
    }
}
