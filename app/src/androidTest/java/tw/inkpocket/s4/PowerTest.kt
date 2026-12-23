package tw.inkpocket.s4

import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.descendants
import androidx.datastore.preferences.core.*
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.*

class PowerTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Pocket

    @Test fun latestUsesIndexAndTieBreaks() = runBlocking {
        val room = Room.inMemoryDatabaseBuilder(app, Library::class.java).build()
        try {
            val s = room.shelf()
            val b = Book("test", "1", "content://test", "B", "", EPUB, 1, 1)
            assertNull(s.latest().first())
            s.merge(listOf(b, b.copy(documentId = "2", title = "A")))
            assertEquals("2", s.latest().first()!!.documentId)
            s.pin("test","1")
            assertEquals("1", s.latest().first()!!.documentId)
            s.opened("test","2",100)
            assertEquals("2", s.latest().first()!!.documentId)
            s.opened("test","1",100)
            assertEquals("1", s.latest().first()!!.documentId)
        } finally { room.close() }
    }

    @Test fun populatedLatestPlan() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("authorShelf") == "true")
        val db = app.db.openHelper.readableDatabase
        val old = "SELECT * FROM Book ORDER BY lastOpenedAt DESC, pinned DESC, title LIMIT 1"
        val current = "SELECT * FROM Book WHERE lastOpenedAt=(SELECT MAX(lastOpenedAt) FROM Book) ORDER BY pinned DESC, title, sourceId, documentId LIMIT 1"
        fun result(query: String) = db.query(query).use { c ->
            assertTrue(c.moveToFirst())
            c.getString(0) to c.getString(1)
        }
        val plan = db.query("EXPLAIN QUERY PLAN $current").use { cursor ->
            buildString { while (cursor.moveToNext()) append(cursor.getString(3)) }
        }
        assertTrue(plan.contains("index_Book_lastOpenedAt"))
        assertEquals(result(old), result(current))
        for ((name, sql) in listOf("previous" to old, "indexed" to current)) {
            val times = List(11) { kotlin.system.measureNanoTime { result(sql) } / 1000 }.sorted()
            android.util.Log.i("InkPerf", "$name latest medianUs=${times[5]}")
        }
    }

    @Test fun oneMorningFailure() = runBlocking {
        val room = Room.inMemoryDatabaseBuilder(app, Library::class.java).build()
        try {
            val db = room.shelf()
            var good = 0
            var bad = 0
            val net = Transport { url, _ ->
                when {
                    "open-meteo" in url -> Payload(inst.context.assets.open("weather.json").use { it.readBytes() }, null)
                    "good" in url -> { good++; Payload(null, "same") }
                    else -> { bad++; throw java.io.IOException() }
                }
            }
            var time = LocalDate.now().atTime(5, 10).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            for (name in listOf("good", "bad")) db.add(Feed(name, NEWS, name, "https://example.invalid/$name", lastSuccess = time - 15 * 60000))
            val sync = SyncCoordinator(app, net, db) { true }
            sync.clock = { time }
            sync.refresh()
            sync.refresh()
            assertEquals(1, good)
            assertEquals(1, bad)
            time += 61000
            sync.refresh()
            assertEquals(1, good)
            assertEquals(2, bad)
        } finally { room.close() }
    }

    @Test fun readingSession() = runBlocking {
        val file = File(app.cacheDir, "synthetic-${System.nanoTime()}.preferences_pb")
        val scope = CoroutineScope(Job() + Dispatchers.IO)
        try {
            val store = PreferenceDataStoreFactory.create(scope = scope) { file }
            val log = ReadingLog(app, store)
            inst.runOnMainSync { log.start() }
            Thread.sleep(150)
            inst.runOnMainSync { log.finish(); log.finish() }
            val r = log.read()
            assertTrue(r.today >= 100)
            assertEquals(1, r.opens)
            assertEquals(1, r.streak)
            log.clear()
            assertEquals(ReadingTotals(0,0,0,0), log.read())
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            file.delete()
        }
        Unit
    }

    @Test fun focusAndModes() {
        val entry = Entry("demo", "a", "測試標題", null, "閱讀測試文字".repeat(450), null)
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            inst.waitForIdleSync()
            scene.onActivity { a ->
                a.preview = HomeData(settings = preferencesOf(usageKey to MODE_READ, toneKey to 2, refreshKey to 5))
                a.article = entry
                a.go(STORY)
                assertEquals(.12f, a.window.attributes.screenBrightness, .001f)
                repeat(3) { a.turn!!(1) }
                val anchor = a.power.offset
                assertTrue(anchor > 0)
                a.power.toggleFocus()
                assertTrue(a.power.focused)
                assertTrue(a.power.offset <= anchor)
                a.turn!!(1)
                assertTrue(a.power.offset > anchor)
                a.onBackPressedDispatcher.onBackPressed()
                assertFalse(a.power.focused)
                assertEquals(STORY, a.screen)
                a.preview = HomeData()
                a.go(AUDIO)
                assertTrue(a.vm.showList.value)
                assertEquals(-1f, a.window.attributes.screenBrightness, .001f)
                val background = a.body
                a.standby.show()
                assertFalse(a.vm.showList.value)
                a.draw()
                assertSame(background, a.body)
                a.standby.stop()
            }
            inst.waitForIdleSync()
            scene.onActivity { a ->
                assertFalse(a.standby.visible)
                assertTrue(a.vm.showList.value)
                a.go(HOME)
                assertFalse(a.vm.showList.value)
            }
        }
    }

    @Test fun repeatedHomeRestartsCountdown() {
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            inst.waitForIdleSync()
            scene.onActivity { a ->
                a.preview = HomeData()
                a.go(HOME)
                assertTrue(a.hasWindowFocus())
                val home = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
                val original = a.intent
                try {
                    repeat(2) {
                        inst.callActivityOnNewIntent(a, home)
                        assertEquals(HOME, a.screen)
                        assertTrue(a.standby.countingDown)
                    }
                    a.preview = HomeData(settings = preferencesOf(idleSeconds to 0))
                    inst.callActivityOnNewIntent(a, home)
                    assertFalse(a.standby.countingDown)
                } finally {
                    // ActivityScenario uses the launch intent to identify lifecycle callbacks.
                    a.intent = original
                }
            }
        }
    }

    @Test fun redrawIntervals() {
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            inst.waitForIdleSync()
            fun solid(): Int? {
                var result: Int? = null
                scene.onActivity { a ->
                    val decor = a.window.decorView
                    val bmp = android.graphics.Bitmap.createBitmap(decor.width, decor.height, android.graphics.Bitmap.Config.ARGB_8888)
                    decor.draw(android.graphics.Canvas(bmp))
                    val first = bmp.getPixel(20, 20)
                    if ((20 until bmp.height step 8).all { y ->
                            (20 until bmp.width step 8).all { x -> bmp.getPixel(x, y) == first }
                        }) result = first
                    bmp.recycle()
                }
                return result
            }
            for (n in listOf(5, 10, 15, 20)) {
                scene.onActivity { a ->
                    a.preview = HomeData(settings = preferencesOf(refreshKey to n))
                    a.go(POWER)
                    repeat(n - 1) { a.power.turned() }
                }
                Thread.sleep(330)
                assertNull(solid())
                scene.onActivity { it.power.turned() }
                Thread.sleep(315)
                assertEquals(android.graphics.Color.BLACK, solid())
                Thread.sleep(170)
                assertEquals(android.graphics.Color.WHITE, solid())
                Thread.sleep(180)
                assertNull(solid())
            }
        }
    }

    @Test fun powerLayouts() {
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            for (route in listOf(POWER, HEALTH, READING)) {
                scene.onActivity { it.go(route) }
                Thread.sleep(350)
                inst.waitForIdleSync()
                scene.onActivity { a ->
                    val views = (a.window.decorView as ViewGroup).descendants.filterIsInstance<TextView>().filter { it.isShown }
                    for (v in views) {
                        val what = "$route ${v.text} ${v.width}x${v.height}"
                        assertTrue(what, v.layout.height <= v.height + 1)
                        if (v.isClickable) assertTrue(what, v.height >= a.dp(48))
                        if (v.text == "返回") assertEquals(what, 0, v.layout.getEllipsisCount(0))
                    }
                }
            }
        }
    }
}
