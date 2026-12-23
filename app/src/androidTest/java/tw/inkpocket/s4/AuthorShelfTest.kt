package tw.inkpocket.s4

import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.descendants
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.allOf
import org.junit.*
import org.junit.Assert.*

class AuthorShelfTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Pocket
    @get:Rule val helper = MigrationTestHelper(inst, Library::class.java)

    @Test fun upgradePopulatesAllBatches() {
        val name = "author-migration-test"
        try {
            helper.createDatabase(name, 4).apply {
                beginTransaction()
                try {
                    for (i in 1..550) {
                        val path = if (i == 2) "no-name.txt" else "子目錄/[小說]-書-$i-甲.epub"
                        execSQL("INSERT INTO Book VALUES ('root',?,'content://test','原書名','原作者','type',10,20,'key',42,1)",
                            arrayOf<Any>(path))
                    }
                    setTransactionSuccessful()
                } finally { endTransaction() }
                close()
            }
            helper.runMigrationsAndValidate(name, 5, true, authorUpgrade).apply {
                query("SELECT COUNT(*) FROM Book WHERE title='原書名' AND author='原作者' AND pinned=1 AND lastOpenedAt=42 AND coverKey='key'").use {
                    assertTrue(it.moveToFirst()); assertEquals(550, it.getInt(0))
                }
                query("SELECT COUNT(*) FROM Book WHERE shelfAuthor='甲' AND category='小說'").use {
                    assertTrue(it.moveToFirst()); assertEquals(549, it.getInt(0))
                }
                query("SELECT shelfAuthor,shelfTitle FROM Book WHERE documentId='no-name.txt'").use {
                    assertTrue(it.moveToFirst()); assertEquals("原作者", it.getString(0)); assertEquals("原書名", it.getString(1))
                }
                close()
            }
        } finally { app.deleteDatabase(name) }
    }

    @Test fun groupsSearchAndManualUpdates() = runBlocking {
        val room = Room.inMemoryDatabaseBuilder(app, Library::class.java).build()
        try {
            val db = room.shelf()
            fun book(id: String) = Book("src", id, "content://test", "內嵌", "", EPUB, 1, 1)
            val a = book("A/[小說]-日出-林甲.epub")
            val b = book("B/[小說]-日出-林甲.epub")
            val c = book("[散文]-日落-林乙.txt")
            db.merge(listOf(a,b,c,book("未標示.epub")))
            assertEquals(listOf(AuthorGroup("林甲",2),AuthorGroup("林乙",1),AuthorGroup(UNKNOWN_AUTHOR,1)),
                db.authors("",0,5).first())
            assertEquals(listOf(AuthorGroup("林乙",1)), db.authors("林",1,1).first())
            assertEquals(2, db.works("林甲",0,5).first().size)
            assertEquals("日落", db.page("林乙",0,0,5).first().single().shelfTitle)
            assertEquals(2, db.page("日出",0,0,5).first().size)
            db.pin("src", a.documentId)
            db.opened("src", a.documentId, 77)
            db.merge(listOf(a.copy(modified=8)))
            assertTrue(db.page("",2,0,4).first().single().pinned)
            assertEquals(77L, db.page("",1,0,4).first().single().lastOpenedAt)
            db.forget(b)
            assertEquals(1,db.authors("林甲",0,5).first().single().total)
        } finally { room.close() }
    }

    @Test fun timeAuthorQueries() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("authorShelf") == "true")
        runBlocking {
            val db = app.shelf
            val group = db.authors("", 0, 6).first().first()
            val keyword = group.name.take(1)
            suspend fun measure(key: String, task: suspend () -> Unit) {
                task()
                val times = List(11) {
                    val start = android.os.SystemClock.elapsedRealtimeNanos()
                    task()
                    (android.os.SystemClock.elapsedRealtimeNanos() - start) / 1000
                }.sorted()
                android.util.Log.i("InkPerf", "$key medianUs=${times[5]} minUs=${times.first()} maxUs=${times.last()}")
            }
            measure("directory") { assertTrue(db.authors("", 0, 6).first().isNotEmpty()) }
            measure("filter") { assertTrue(db.authors(keyword, 0, 6).first().isNotEmpty()) }
            measure("works") { assertTrue(db.works(group.name, 0, 4).first().isNotEmpty()) }
        }
    }

    private fun ActivityScenario<MainActivity>.await(check: (MainActivity) -> Boolean) {
        repeat(180) {
            inst.waitForIdleSync()
            var ready = false
            onActivity { ready = check(it) }
            if (ready) return
            Thread.sleep(50)
        }
        error("Shelf timeout")
    }

    @Test fun searchAlwaysUsesWholeShelf() {
        val term = "救援"
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            scene.onActivity { it.go(BOOKS) }
            for ((mode, tab) in listOf("作者", "釘選", "最近").withIndex()) {
                onView(allOf(withText(tab), hasSibling(withText("搜尋")))).perform(click())
                scene.await { it.data.shelfQuery.mode == mode && it.data.shelfQuery.q.isEmpty() }
                onView(withText("搜尋")).perform(click())
                onView(isAssignableFrom(EditText::class.java)).inRoot(isDialog()).perform(replaceText(term))
                onView(withText("搜尋")).inRoot(isDialog()).perform(click())
                scene.await { it.data.shelfQuery.q == term }
                scene.onActivity { assertEquals(ShelfQuery(q = term, rows = it.rows), it.data.shelfQuery) }
            }
        }
    }

    @Test fun authorNavigation() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("authorShelf") == "true")
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            lateinit var chosen: AuthorGroup
            var offset = 0
            scene.onActivity { it.go(BOOKS) }
            scene.await { it.data.authors.isNotEmpty() && it.data.shelfQuery == it.vm.query.value }
            scene.onActivity { a ->
                assertTrue(a.body.descendants.filterIsInstance<TextView>().any { it.text=="作者" })
                assertTrue(a.body.descendants.filterIsInstance<TextView>().none { it.text=="全部" })
                a.turn!!.invoke(1)
            }
            scene.await { it.data.shelfQuery.start>0 && it.data.authors.isNotEmpty() }
            scene.onActivity { a ->
                offset = a.data.shelfQuery.start
                chosen = a.data.authors.first()
                assertTrue(a.body.descendants.first { it.contentDescription=="${chosen.name}，${chosen.total} 本" }.performClick())
            }
            scene.await { it.data.shelfQuery.author == chosen.name && it.data.books.isNotEmpty() }
            scene.onActivity { a ->
                assertTrue(a.data.books.all { it.shelfAuthor == chosen.name })
                if (chosen.total > a.rows) a.turn!!.invoke(1)
            }
            scene.await { chosen.total <= it.rows || it.data.shelfQuery.start > 0 }
            scene.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            scene.await { it.data.shelfQuery.directory && it.data.shelfQuery.start == offset }
            scene.onActivity { a ->
                assertEquals(chosen, a.data.authors.first())
                a.vm.query.value = ShelfQuery(filter=chosen.name, rows=a.data.shelfQuery.rows)
            }
            scene.await { it.data.shelfQuery.filter==chosen.name && it.data.authors.isNotEmpty() }
            scene.onActivity { a ->
                assertTrue(a.data.authors.any { it == chosen })
                assertTrue(a.body.descendants.filter(View::isClickable).all { it.height >= a.dp(48)-1 })
            }
        }
    }
}
