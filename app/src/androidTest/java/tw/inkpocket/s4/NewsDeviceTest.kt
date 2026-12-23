package tw.inkpocket.s4

import android.os.Bundle
import android.widget.TextView
import androidx.core.view.descendants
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
                assertEquals(7, it.getInt(0))
                assertEquals(6, it.getInt(1))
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
        assertEquals(7, feeds.size)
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
        assertEquals(6, db.feeds().first().count { it.kind == NEWS })
        assertEquals(0, db.feeds().first().first { it.id == feed.id }.quota)
        assertEquals(1, db.used("2026-12-21").size)
        assertTrue(db.used("2026-12-22").isEmpty())
        assertEquals(123L, db.article(feed.id, "b")!!.readAt)
        assertEquals(b.text, db.article(feed.id,"b")!!.text)
        reopened.close()
        app.deleteDatabase(name)
        Unit
    }

    @Test fun offlineTraditionalNews() = runBlocking {
        val room = Room.inMemoryDatabaseBuilder(app, Library::class.java).build()
        try {
            val db = room.shelf()
            val feed = Feed("test", NEWS, "test", "https://example.invalid/feed")
            val xml = """<rss><channel><title>美国之音</title><item><guid>新闻</guid>
                <title>台湾科技发展</title><description>理发师发现头发</description></item></channel></rss>"""
            val data = Transport { _, _ -> Payload(xml.toByteArray(), null) }.subscription(feed).data!!
            db.add(feed)
            db.import(feed, data, null, 1)
            db.star(feed.id, "新闻")
            db.read(feed.id, "新闻", 42)
            db.import(feed, data, null, 2)
            val story = db.article(feed.id, "新闻")!!
            assertEquals("理髮師發現頭髮", story.text)
            assertEquals(42L, story.readAt)
            assertEquals(story.title, db.saved().first().single().title)
            for (term in listOf("台灣", "臺灣", "台湾", "頭髮", "头发")) {
                val query = articleQuery(preferencesOf(includeKey to term))
                assertEquals(term, story.title, db.filtered(query).first().single().title)
            }
            assertTrue(db.filtered(articleQuery(preferencesOf(excludeKey to "发展"))).first().isEmpty())
        } finally {
            room.close()
        }
    }

    // Explicit network opt-in. The device's subscriptions and reading history are not used.
    @Test fun liveVoa() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("voa") == "true")
        val feed = Feed("voa", NEWS, "VOA", "https://www.voachinese.com/api/zm_yql-vomx-tpeybti")
        val payload = Web().fetch(feed.url, null)
        val original = parseFeed(feed.id, payload.bytes!!)
        val vm = Runtime.getRuntime()
        fun usedHeap() = (vm.totalMemory() - vm.freeMemory()) / 1024
        val before = usedHeap()
        val start = android.os.SystemClock.elapsedRealtime()
        val data = Transport { _, _ -> payload }.subscription(feed).data!!
        val millis = android.os.SystemClock.elapsedRealtime() - start
        val after = usedHeap()
        assertTrue(data.title, "美國之音" in data.title)
        assertEquals(original.entries.map { it.stableId to it.url }, data.entries.map { it.stableId to it.url })
        val pairs = original.entries.zip(data.entries)
        val titles = pairs.count { (a,b) -> a.title != b.title }
        val bodies = pairs.count { (a,b) -> a.text != b.text }
        assertTrue(titles > 0 && bodies > 0)
        val room = Room.inMemoryDatabaseBuilder(app, Library::class.java).build()
        try {
            val db = room.shelf()
            db.add(feed)
            db.import(feed, data, null, 1)
            suspend fun find(term: String) = db.filtered(articleQuery(preferencesOf(includeKey to term))).first()
            val hits = find("美國")
            assertTrue(hits.isNotEmpty())
            assertEquals(hits, find("美国"))
            val hit = hits.first { "美國" in db.article(it.feedId, it.stableId)!!.text }
            val article = db.article(hit.feedId, hit.stableId)!!
            assertFalse("美国" in article.text)
            val persistedFeeds = db.feeds().first()
            ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
                inst.waitForIdleSync()
                scene.onActivity { a ->
                    a.preview = HomeData(feeds = persistedFeeds, news = hits)
                    a.go(NEWS)
                    fun texts() = a.body.descendants.filterIsInstance<TextView>().map { it.text.toString() }
                    assertTrue(texts().any { hits.first().title in it })
                    a.article = article
                    a.go(STORY)
                    assertTrue(texts().any { it.contains(article.title.take(5)) })
                }
            }
            inst.sendStatus(0, Bundle().apply {
                putString("stream", "VOA entries=${pairs.size} convertedTitles=$titles convertedBodies=$bodies " +
                    "matches=${hits.size} parseAndConvertMs=$millis heapKiB=$before->$after " +
                    "limitKiB=${vm.maxMemory()/1024}\n")
            })
        } finally {
            room.close()
        }
    }

    // Opt in only after the device has synchronized. No live article is marked read by this check.
    @Test fun cachedMorning() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("cache") == "true")
        val s = app.shelf
        val enabled = s.feeds().first().filter { it.enabled && it.kind == NEWS }
        val articles = distinctNews(s.filtered(articleQuery(preferencesOf())).first())
        val read = s.used(LocalDate.now().toString())
        val picks = digest(articles, enabled, read)
        val available = enabled.associate { feed ->
            val quota = (feed.quota - read.count { it.feedId == feed.id }).coerceAtLeast(0)
            feed.id to minOf(quota, articles.count { it.feedId == feed.id && it.readAt == 0L })
        }
        val expected = minOf((10 - read.size).coerceAtLeast(0), available.values.sum())
        assertEquals(expected, picks.size)
        assertEquals(minOf(expected, available.values.count { it > 0 }), picks.distinctBy { it.feedId }.size)
        for ((id, entries) in picks.groupBy { it.feedId }) assertTrue(entries.size <= available.getValue(id))
        // A daily quota can be exhausted, or the picks can all be short summaries.
        val body = articles.firstNotNullOfOrNull {
            s.article(it.feedId, it.stableId)?.takeIf { article -> article.text.length > 500 }
        } ?: error("Need a cached long article to test pagination")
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
