package tw.inkpocket.s4

import android.view.View
import android.widget.TextView
import androidx.core.view.descendants
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class RadioTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Pocket

    @Test fun liveControls() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("radio") == "true")
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            fun await(check: (MainActivity) -> Boolean) {
                repeat(150) {
                    var ok = false
                    scene.onActivity { ok = check(it) }
                    if (ok) return
                    Thread.sleep(100)
                }
                error("Timed out waiting for radio controls")
            }
            fun tap(description: String) {
                inst.waitForIdleSync()
                scene.onActivity { a -> a.body.descendants.first { it.contentDescription == description }.performClick() }
            }
            try {
                scene.onActivity { it.go(AUDIO); it.connectPlayer { player -> player.volume = 0f } }
                await { it.controller?.volume == 0f && it.data.feeds.isNotEmpty() }
                tap(RADIO)
                val first = presetStations[0]
                val second = presetStations[1]
                tap(first.name)
                await { it.controller?.isPlaying == true && it.currentRadio == first }
                tap(second.name)
                await { it.controller?.isPlaying == true && it.currentRadio == second && it.controller!!.currentPosition > 300 }
                scene.onActivity { it.go(HOME) }
                await { a -> a.body.descendants.any { it.contentDescription == second.name } }
                scene.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                Thread.sleep(5000)
                scene.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                await { it.controller?.isPlaying == true && it.currentRadio == second && it.controller!!.currentPosition > 4000 }
                tap("停止")
                await { it.controller?.currentMediaItem == null && it.controller?.isPlaying == false }
            } finally {
                scene.onActivity { it.stopStation(); it.controller?.volume = 1f }
            }
        }
    }

    @Test fun newStationVisible() {
        val name = "S4-Test"
        val url = "https://example.invalid/" + java.util.UUID.randomUUID()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                lateinit var saved: Job
                scene.onActivity { a ->
                    a.go(RADIO)
                    a.radioFavorites = true
                    saved = a.persistStation(name, url)
                }
                runBlocking { withTimeout(8000) { saved.join() } }
                inst.waitForIdleSync()
                scene.onActivity { a ->
                    assertFalse(a.radioFavorites)
                    assertTrue(a.page > 0)
                    assertTrue(a.body.descendants.any { it.contentDescription == name })
                }
            }
        } finally {
            runBlocking {
                app.preferences.edit { p ->
                    p.stations().find { it.url == url }?.let { p.removeStation(it.id) }
                }
            }
        }
    }

    @Test fun tabsAndFavorites() {
        val station = presetStations.first()
        val stars = runBlocking { app.preferences.data.first()[radioStars] }
        val wasStarred = station.id in stars.orEmpty()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                fun tap(description: String) {
                    inst.waitForIdleSync()
                    scene.onActivity { a ->
                        a.body.descendants.first { it.contentDescription == description }.performClick()
                    }
                }
                scene.onActivity { it.go(AUDIO) }
                tap(RADIO)
                inst.waitForIdleSync()
                scene.onActivity { a ->
                    assertEquals(RADIO, a.screen)
                    val names = a.body.descendants.filterIsInstance<TextView>().map { it.text.toString() }.toList()
                    if (a.data.settings.stations() == presetStations && !a.large) {
                        for (s in presetStations) assertTrue(s.name, s.name in names)
                    }
                    for (v in a.body.descendants.filter(View::isClickable)) {
                        assertTrue(v.contentDescription.toString(), v.height >= a.dp(48) && v.width >= a.dp(48))
                    }
                }
                if (!wasStarred) tap("收藏" + station.name)
                runBlocking { withTimeout(5000) { app.preferences.data.first { station.id in it[radioStars].orEmpty() } } }
                tap("收藏")
                tap("全部")
                tap("Podcast")
                scene.onActivity { assertEquals(AUDIO, it.screen) }
            }
        } finally {
            if (!wasStarred) runBlocking {
                app.preferences.edit { p ->
                    if (station.id in p[radioStars].orEmpty()) p.toggleStation(station.id)
                    if (stars == null && p[radioStars].orEmpty().isEmpty()) p.remove(radioStars)
                }
            }
        }
    }
}
