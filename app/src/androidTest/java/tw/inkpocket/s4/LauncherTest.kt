package tw.inkpocket.s4

import android.widget.TextView
import androidx.core.view.descendants
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LauncherTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Pocket

    @Test fun newsReuseAndInvalidation() {
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            inst.waitForIdleSync()
            scene.onActivity { a ->
                val source = Feed("feed", NEWS, "測試來源", "https://example.invalid/")
                val published = 1704110400000L
                val news = List(4) { Entry(source.id, "$it", "測試標題 $it", null, "本文", published, contentType = "來源內文") }
                val preview = HomeData(news = news, feeds = listOf(source))
                a.preview = preview
                a.go(NEWS)
                val initial = a.body
                fun visible() = a.body.descendants.filterIsInstance<TextView>()
                    .filter { it.isShown }.map { it.text.toString() }.toList()
                assertEquals(3, a.rows)
                assertEquals(news.take(3).map { "● " + it.title }, visible().filter { it.startsWith("●") })
                assertFalse(visible().any { source.title in it || timestamp(published).take(5) in it || "全文" in it })
                a.turn!!(1)
                assertSame(initial, a.body)
                assertEquals(1, a.page)
                assertTrue("● 測試標題 ${a.rows}" in visible())
                assertFalse("● 測試標題 1" in visible())
                a.turn!!(1)
                assertEquals(1, a.page)
                a.go(MORE)
                a.go(NEWS)
                assertSame(initial, a.body)
                assertEquals(0, a.page)
                assertTrue("● 測試標題 0" in visible())
                a.go(FILTERS)
                val changed = news.first().copy(starred = true, readAt = 10)
                a.preview = HomeData(news = listOf(changed), saved = listOf(changed))
                a.onBackPressedDispatcher.onBackPressed()
                assertNotSame(initial, a.body)
                assertTrue("★ 測試標題 0" in visible())
                assertNull(a.turn)
                a.favorites = true
                a.draw()
                assertTrue("收藏 · 1" in visible())
                a.preview = preview
                a.draw()
                assertTrue("尚未收藏新聞" in visible())
                a.favorites = false
                a.article = news.first()
                a.go(STORY)
                val story = visible().joinToString()
                assertTrue(story, timestamp(published) in story && source.title in story)
            }
        }
    }

    @Test fun boundedEpisodeQueries() = runBlocking {
        val room = Room.inMemoryDatabaseBuilder(app, Library::class.java).build()
        try {
            val s = room.shelf()
            listOf("a", "b").forEach { s.add(Feed(it, AUDIO, it, "https://example.invalid/$it")) }
            val items = (0..12).map { i ->
                Episode(if (i % 2 == 0) "a" else "b", "$i", "$i", "https://example.invalid/$i",
                    publishedAt = i.toLong(), localFile = if (i == 3) "local" else null)
            }
            s.putEpisodes(items)
            assertEquals(items.last(), s.latestEpisode().first())
            assertEquals(ShowStats("a", 7, 12L), s.showStats().first().first { it.feedId == "a" })
            assertEquals(items.reversed().drop(4).take(5), s.episodePage(null, false, 5, 4).first())
            s.save("b", "1", 5, 10, 100)
            assertEquals("1", s.latestEpisode().first()!!.stableId)
            assertEquals(5L, s.watchEpisode("b", "1").first()!!.positionMs)
            s.toggle("b")
            assertEquals(items.last(), s.latestEpisode().first())
            assertEquals(items.reversed().filter { it.feedId == "a" }, s.episodePage(null, false, 20, 0).first())
            assertEquals(listOf(items[3]), s.episodePage(null, true, 5, 0).first())
            assertEquals(listOf("local"), s.audioPaths("b"))
            assertEquals(listOf(items[6], items[4]), s.episodePage("a", false, 2, 3).first())
        } finally {
            room.close()
        }
    }

    @Test fun cachedEpisodeNavigation() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("cache") == "true")
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            fun waitUntil(check: (MainActivity) -> Boolean) {
                repeat(200) {
                    var ready = false
                    scene.onActivity { ready = check(it) }
                    if (ready) return
                    Thread.sleep(50)
                }
                fail("Timed out waiting for cached screen")
            }
            scene.onActivity { it.go(AUDIO) }
            waitUntil { it.data.shows.isNotEmpty() }
            scene.onActivity { a ->
                a.showId = a.data.shows.values.first { it.total > 10 }.feedId
                a.go(EPISODES)
            }
            waitUntil { it.turn != null }
            scene.onActivity { a ->
                assertEquals(0, a.page)
                a.turn!!(1)
            }
            waitUntil { it.page == 1 && it.turn != null }
            scene.onActivity { a ->
                val items = a.vm.audioPage.value!!.second
                assertTrue(items.size <= a.rows + 1)
                assertTrue(items.all { it.feedId == a.showId })
                a.showPlayer(items.first())
                assertEquals(PLAYER, a.screen)
                a.onBackPressedDispatcher.onBackPressed()
                assertEquals(EPISODES, a.screen)
                assertEquals(1, a.page)
                a.turn!!(-1)
            }
            waitUntil { it.page == 0 && it.turn != null }
            scene.onActivity { a -> a.go(MORE); a.go(APPS) }
            waitUntil { it.launchable != null }
            scene.onActivity { a ->
                val apps = a.launchable
                assertFalse(apps.isNullOrEmpty())
                a.turn?.invoke(1)
                assertSame(apps, a.launchable)
            }
        }
    }

    @Test fun controllerOnDemand() {
        val connected = CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            inst.waitForIdleSync()
            scene.onActivity { a ->
                if (!app.playerRunning) assertNull(a.controller)
                a.go(AUDIO)
                a.connectPlayer { connected.countDown() }
            }
            assertTrue(connected.await(12, TimeUnit.SECONDS))
            scene.onActivity { a -> assertFalse(a.controller!!.isPlaying) }
        }
    }
}
