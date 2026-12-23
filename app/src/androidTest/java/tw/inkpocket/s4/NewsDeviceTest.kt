package tw.inkpocket.s4

import androidx.datastore.preferences.core.preferencesOf
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.time.LocalDate

class NewsDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Pocket
    @get:Rule val helper = MigrationTestHelper(inst, Library::class.java)

    @Test fun preserveSubscriptions() {
        val name = "news-upgrade-test"
        helper.createDatabase(name, 2).apply {
            execSQL("INSERT INTO Feed VALUES ('custom','新聞','local',?,NULL,100,0)", arrayOf(catalog.first().url))
            execSQL("INSERT INTO Entry VALUES ('custom','1','title',NULL,'offline body',1,12,1)")
            close()
        }
        helper.runMigrationsAndValidate(name, 3, true, Library.newsUpgrade).apply {
            query("SELECT COUNT(*),SUM(enabled) FROM Feed").use {
                assertTrue(it.moveToFirst())
                assertEquals(5, it.getInt(0))
                assertEquals(4, it.getInt(1))
            }
            query("SELECT text,readAt,starred FROM Entry WHERE feedId='custom'").use {
                assertTrue(it.moveToFirst())
                assertEquals("offline body", it.getString(0))
                assertEquals(12L, it.getLong(1))
                assertEquals(1, it.getInt(2))
            }
            close()
        }
    }

    @Test fun filtersAndPersistentChoices() = runBlocking {
        val name = "news-fresh-test.db"
        app.deleteDatabase(name)
        fun open() = Room.databaseBuilder(app, Library::class.java, name).addCallback(Library.create).build()
        val room = open()
        val s = room.shelf()
        val feeds = s.feeds().first().filter { it.kind == NEWS }
        assertEquals(5, feeds.size)
        val feed = feeds.first()
        val e = Entry(feed.id, "a", "Android", null, "處理器", 20, starred = true)
        val b = e.copy(stableId = "b", title = "新產品", text = "低功耗 LiNUX", starred = false, contentType = "來源內文")
        s.put(e)
        s.put(b)
        s.put(b.copy(stableId = "c", text = "Linux 股價"))
        suspend fun selected(include: String, exclude: String) = s.filtered(
            articleQuery(preferencesOf(includeKey to include, excludeKey to exclude))
        ).first().map { it.stableId }.sorted()
        assertEquals(listOf("a", "b"), selected("android、linux", "股價"))
        assertEquals(listOf("b", "c"), selected("", "處理器"))
        assertTrue(selected("x' OR 1=1 --", "").isEmpty())
        s.put(e.copy(stableId = "d", title = "用AI開發", starred = false))
        s.put(e.copy(stableId = "e", title = "AirPods", starred = false))
        s.put(e.copy(stableId = "f", title = "OpenAI", starred = false))
        assertEquals(listOf("d"), selected("ai", ""))
        assertEquals(listOf("d", "f"), selected("AI、OpenAI", ""))
        assertEquals(listOf("e"), selected("Air", "AI"))
        s.readMorning(b, "2026-12-21", 123)
        s.import(feed, ParsedFeed("test", listOf(b.copy(text = "", contentType = "僅標題")), emptyList()), null, 1)
        s.adjustQuota(feed.id, 10)
        assertEquals(10, s.feeds().first().first { it.id == feed.id }.quota)
        s.adjustQuota(feed.id, -20)
        s.toggle(feed.id)
        assertTrue(selected("", "").isEmpty())
        assertEquals("a", s.saved().first().single().stableId)
        s.remove(feeds.last().id)
        room.close()
        val reopened = open()
        val db = reopened.shelf()
        assertEquals(4, db.feeds().first().count { it.kind == NEWS })
        assertEquals(0, db.feeds().first().first { it.id == feed.id }.quota)
        assertEquals(1, db.used("2026-12-21").size)
        assertTrue(db.used("2026-12-22").isEmpty())
        assertEquals(123L, db.article(feed.id, "b")!!.readAt)
        assertEquals(b.text, db.article(feed.id,"b")!!.text)
        reopened.close()
        app.deleteDatabase(name)
        Unit
    }

    // Opt in only after the device has synchronized. No live article is marked read by this check.
    @Test fun cachedMorning() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("cache") == "true")
        val s = app.shelf
        val enabled = s.feeds().first().filter { it.enabled && it.kind == NEWS }
        val articles = distinctNews(s.filtered(articleQuery(preferencesOf())).first())
        val ten = digest(articles, enabled, s.used(LocalDate.now().toString()))
        assertEquals(10, ten.size)
        assertEquals(5, ten.map { it.feedId }.distinct().size)
        val body = ten.map { s.article(it.feedId, it.stableId)!! }.maxBy { it.text.length }
        assertTrue(body.text.length > 500)
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            scene.onActivity {
                it.preview = HomeData(feeds = enabled, news = articles)
                it.article = body
                it.go(STORY)
            }
            inst.waitForIdleSync()
            scene.onActivity {
                assertNotNull(it.turn)
                it.turn!!(1)
                assertEquals(1, it.page)
            }
        }
        Unit
    }
}
