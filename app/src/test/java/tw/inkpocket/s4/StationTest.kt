package tw.inkpocket.s4

import androidx.datastore.preferences.core.mutablePreferencesOf
import org.junit.Assert.*
import org.junit.Test

class StationTest {
    @Test fun presetsAreStreamsAndNeverEpisodes() {
        val prefs = mutablePreferencesOf()
        assertEquals(6, prefs.stations().distinctBy { it.id }.size)
        assertEquals(6, prefs.stations().distinctBy { it.url }.size)
        for (s in prefs.stations()) {
            assertEquals(s.url, https(s.url))
            assertTrue(s.mediaId.isStationId())
            assertFalse((s.mediaId + "/episode").isStationId())
        }
    }

    @Test fun customStationAndFavorites() {
        val prefs = mutablePreferencesOf()
        val station = prefs.saveStation(" 台一 ", "https://example.org/music#abc")
        assertEquals("台一", station.name)
        assertEquals("https://example.org/music", station.url)
        prefs.toggleStation(station.id)
        prefs.toggleStation("bcc")
        val updated = prefs.saveStation("台二", "https://example.org/live", station.id)
        val saved = prefs.toPreferences()
        assertEquals(presetStations + updated, saved.stations())
        assertTrue(updated.id in saved[radioStars].orEmpty())
        prefs.removeStation(updated.id)
        assertEquals(presetStations, prefs.stations())
        assertEquals(setOf("bcc"), prefs[radioStars])
        prefs.toggleStation("bcc")
        assertTrue(prefs[radioStars].orEmpty().isEmpty())
    }

    @Test fun invalidOrDuplicateStationRejected() {
        val prefs = mutablePreferencesOf()
        for (url in listOf("http://example.org", "https://user:pass@example.org", "file:///a.mp3",
            "not a url", presetStations.first().url + "#x")) {
            assertThrows(IllegalArgumentException::class.java) { prefs.saveStation("台", url) }
        }
        assertThrows(IllegalArgumentException::class.java) { prefs.removeStation("bcc") }
        assertThrows(IllegalArgumentException::class.java) { prefs.saveStation("台", "https://example.org", "bcc") }
        assertEquals(presetStations, prefs.stations())
    }

    @Test fun retriesBoundedUntilStable() {
        val budget = ReconnectBudget()
        assertEquals(2000L, budget.nextDelay(0))
        budget.playing(2200)
        assertEquals(5000L, budget.nextDelay(2400))
        assertEquals(10000L, budget.nextDelay(8000))
        assertNull(budget.nextDelay(19000))
        budget.reset()
        assertEquals(2000L, budget.nextDelay(20000))
        budget.playing(22200)
        assertEquals(2000L, budget.nextDelay(52200))
    }
}
