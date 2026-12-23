package tw.inkpocket.s4

import android.os.Debug
import android.util.Log
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.*
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.*
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

class DeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Pocket
    private fun fixture(name: String) = inst.context.assets.open(name).use { it.readBytes() }

    @get:Rule val helper = MigrationTestHelper(inst, Library::class.java)
    @Test fun migration() {
        helper.createDatabase("migration_test", 1).apply {
            execSQL("INSERT INTO Episode VALUES ('test','one','title','uri',100,38,NULL,'',7,NULL)")
            close()
        }
        helper.runMigrationsAndValidate("migration_test", 2, true, Library.upgrade).apply {
            query("SELECT positionMs FROM Episode").use { assertTrue(it.moveToFirst()); assertEquals(38, it.getInt(0)) }
            close()
        }
    }

    @Test fun screens() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText(BOOKS)).perform(click())
            onView(withText("我的書架")).check(matches(isDisplayed()))
            onView(withText("搜尋")).perform(click())
            pressBack()
            onView(withText(MORE)).perform(click())
            onView(withText("訂閱與同步")).check(matches(isDisplayed()))
            onView(withText(HOME)).perform(click())
            onView(withText(NEWS)).perform(click())
            onView(withText("晨間十則")).check(matches(isDisplayed()))
            onView(withText(AUDIO)).perform(click())
            onView(withText("接著聽")).check(matches(isDisplayed()))
        }
    }

    @Test fun syncAndOffline() = runBlocking {
        val room = Room.inMemoryDatabaseBuilder(app, Library::class.java).build()
        val db = room.shelf()
        val hits = AtomicInteger()
        var fail = 0
        val net = Transport { url, _ ->
            if ("open-meteo" in url) Payload(fixture("weather.json"), null)
            else {
                hits.incrementAndGet()
                when (fail) {
                    1 -> Payload(fixture("broken.xml"), null)
                    2 -> throw IOException("timeout")
                    else -> Payload(fixture("news.xml"), "123")
                }
            }
        }
        var online = true
        val sync = SyncCoordinator(app, net, db) { online }
        val f = Feed("rss", NEWS, "", "https://example.invalid/feed")
        db.add(f)
        coroutineScope { repeat(10) { launch(Dispatchers.IO) { sync.refresh() } } }
        assertEquals(1, hits.get())
        assertEquals(2, db.articles().first().size)
        db.read("rss","A1",100)
        db.star("rss","A1")
        sync.refresh(true)
        val a = f.copy(id = "atom", url = "https://example.invalid/atom")
        db.add(a)
        db.import(a, parseFeed("atom", fixture("atom.xml")), null, 1)
        assertEquals(3, db.articles().first().size)
        assertTrue(db.article("rss","A1")!!.starred)
        assertEquals(100L, db.article("rss","A1")!!.readAt)
        assertFalse(db.article("atom","A1")!!.starred)
        fail = 1
        sync.refresh(true)
        fail = 2
        sync.refresh(true)
        online = false
        sync.refresh(true)
        assertEquals("海岸吹起北風。", db.article("rss","A1")!!.text)
        assertEquals("123", db.feeds().first().first { it.id == "rss" }.etag)
        val pod = f.copy(id = "pod", kind = AUDIO, url = "https://example.invalid/podcast")
        db.add(pod)
        val parsed = parseFeed("pod", fixture("podcast.xml"))
        db.import(pod, parsed, null, 1)
        db.save("pod","ep18",400,1000,2)
        db.import(pod, parsed, null, 3)
        assertEquals(400L, db.episodes().first().single().positionMs)
        room.close()
    }

    @Test fun scale() = runBlocking {
        val name = "synthetic-scale.db"
        app.deleteDatabase(name)
        fun create() = Room.databaseBuilder(app, Library::class.java, name).build()
        var room = create()
        var index = BookIndex(app, room.shelf())
        var peak = 0
        suspend fun bulk(change: Boolean): Int {
            var total = 0
            for (start in 0 until 13618 step 64) {
                val batch = (start until minOf(start + 64, 13618)).map { i ->
                    Book("synthetic", "$i", "content://synthetic/$i", "Title $i", "writer",
                        "text/plain", 100, if (change && i == 10) 2 else 1)
                }
                total += index.ingest(batch, false)
                if (start % 1024 == 0) peak = maxOf(peak, Debug.getPss().toInt())
            }
            return total
        }
        val initial = measureTimeMillis { assertEquals(13618, bulk(false)) }
        room.close()
        room = create()
        index = BookIndex(app, room.shelf())
        val home = measureTimeMillis { assertNotNull(room.shelf().latest().first()) }
        val incremental = measureTimeMillis { assertEquals(1, bulk(true)) }
        Log.i("PocketTest", "initial=$initial home=$home delta=$incremental sampledPssKiB=$peak")
        room.close()
        app.deleteDatabase(name)
        Unit
    }
}
