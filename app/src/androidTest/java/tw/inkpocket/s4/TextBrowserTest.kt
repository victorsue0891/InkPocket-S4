package tw.inkpocket.s4

import android.os.Bundle
import android.view.KeyEvent
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TextBrowserTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val entry = Entry("test", "one", "標題", "https://example.invalid/one", "這是摘要。".repeat(80), 1)
    private val volumeMinus = KeyEvent.KEYCODE_VOLUME_DOWN
    private val volumePlus = KeyEvent.KEYCODE_VOLUME_UP

    private fun MainActivity.sideKey(code: Int) {
        val down = KeyEvent(KeyEvent.ACTION_DOWN, code)
        assertTrue(window.decorView.dispatchKeyEvent(down))
        assertTrue(window.decorView.dispatchKeyEvent(KeyEvent.changeTimeRepeat(down, down.eventTime + 500, 1)))
        assertTrue(window.decorView.dispatchKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
    }

    @Test fun volumeKeysPageNewsAndStoriesOncePerPress() {
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            scene.onActivity { a ->
                val items = List(12) { entry.copy(stableId = "$it") }
                a.preview = HomeData(news = items, saved = items)
                for (saved in listOf(false, true)) {
                    a.favorites = saved
                    a.go(NEWS)
                    a.sideKey(volumePlus)
                    assertEquals(0, a.page)
                    a.sideKey(volumeMinus)
                    assertEquals(1, a.page)
                    a.sideKey(volumePlus)
                    assertEquals(0, a.page)
                    repeat(12) { a.sideKey(volumeMinus) }
                    assertEquals(items.lastIndex / a.rows, a.page)
                }
                a.preview = HomeData()
                a.go(NEWS)
                assertNull(a.turn)
                a.sideKey(volumeMinus)
                assertEquals(0, a.page)
                a.article = entry
                a.go(STORY)
                a.sideKey(volumeMinus)
                assertEquals(1, a.page)
                a.sideKey(volumePlus)
                assertEquals(0, a.page)
                val down = KeyEvent(KeyEvent.ACTION_DOWN, volumeMinus)
                assertTrue(a.window.decorView.dispatchKeyEvent(down))
                a.go(BOOKS)
                assertTrue(a.window.decorView.dispatchKeyEvent(KeyEvent.changeTimeRepeat(down, down.eventTime + 500, 1)))
                assertTrue(a.window.decorView.dispatchKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
                assertEquals(0, a.page)
            }
        }
    }

    private fun MainActivity.tap(name: String) {
        assertTrue(body.descendants.filterIsInstance<TextView>().first { it.text == name }.performClick())
    }

    private fun ActivityScenario<LargeTextActivity>.awaitText(value: String) {
        repeat(200) {
            var ready = false
            onActivity { a -> ready = a.body.descendants.filterIsInstance<TextView>().any { value in it.text } }
            if (ready) return
            Thread.sleep(50)
        }
        error("Missing text: $value")
    }

    private fun LargeTextActivity.startReading(client: OkHttpClient, story: Entry = entry) {
        preview = HomeData(news = listOf(story))
        browser = TextBrowser(this) { articleCall(it, client) }
        article = story
        morning = listOf(story)
        go(STORY)
        turn!!(1)
        tap("原文")
    }

    private fun Interceptor.Chain.reply(html: String, status: Int = 200) = Response.Builder()
        .request(request()).protocol(Protocol.HTTP_1_1).code(status).message("test")
        .body(html.toResponseBody()).build()

    @Test fun followLinkFocusAndBack() {
        val client = secureClient.newBuilder().addInterceptor {
            val heading = if (it.request().url.encodedPath == "/one") "第一篇" else "第二篇"
            it.reply("<article><h1>$heading</h1><p>${"這是正文。".repeat(100)}<a href='/two'>連結</a></p></article>")
        }.build()
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            scene.onActivity { it.startReading(client) }
            scene.awaitText("文中連結")
            scene.onActivity { a ->
                assertEquals(ORIGINAL, a.screen)
                a.tap("專注")
                assertTrue(a.power.focused)
                a.sideKey(volumeMinus)
                assertEquals(1, a.page)
                a.sideKey(volumePlus)
                assertEquals(0, a.page)
                a.onBackPressedDispatcher.onBackPressed()
                a.sideKey(volumeMinus)
                assertEquals(1, a.page)
                a.tap("文中連結")
            }
            onView(withText("連結\nexample.invalid")).inRoot(isDialog()).perform(click())
            scene.awaitText("第二篇")
            scene.onActivity { a ->
                a.tap("返回")
                assertEquals(ORIGINAL, a.screen)
                assertEquals(1, a.page)
                a.onBackPressedDispatcher.onBackPressed()
                assertEquals(STORY, a.screen)
                assertEquals(1, a.page)
                assertEquals(listOf(entry), a.morning)
                assertEquals(entry, a.article)
            }
        }
    }

    @Test fun useLabeledRssContentWhenPublisherDeclines() {
        val client = secureClient.newBuilder().addInterceptor { it.reply("", 403) }.build()
        val story = entry.copy(contentType = "來源內文", text = "訂閱文字。".repeat(80))
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            scene.onActivity { it.startReading(client, story) }
            scene.awaitText("重試")
            scene.onActivity { a ->
                assertTrue(a.body.descendants.filterIsInstance<TextView>().any { it.text == "RSS" })
                a.turn!!(1)
                assertTrue(a.body.descendants.filterIsInstance<TextView>().any { "訂閱文字" in it.text })
                a.tap("返回")
                assertEquals(STORY, a.screen)
                assertEquals(story, a.article)
            }
        }
    }

    @Test fun retryAndCancel() {
        val started = CountDownLatch(1)
        var count = 0
        lateinit var retry: Call
        val client = secureClient.newBuilder().addInterceptor {
            if (++count == 1) it.reply("", 403) else {
                retry = it.call()
                started.countDown()
                repeat(200) { if (!retry.isCanceled()) Thread.sleep(10) }
                it.reply("<article><p>${entry.text}</p></article>")
            }
        }.build()
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            scene.onActivity { it.startReading(client) }
            scene.awaitText("網站限制存取")
            scene.onActivity { it.tap("重試") }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            scene.onActivity {
                it.sideKey(volumeMinus)
                assertEquals(0, it.page)
                it.tap("返回")
                assertTrue(retry.isCanceled())
                assertEquals(STORY, it.screen)
                assertEquals(1, it.page)
            }
        }
    }

    // Opt-in. Read one public link per known publisher without changing read or saved state.
    @Test fun livePublishers() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("web") == "true")
        val hosts = setOf("www.bbc.com", "www.cna.com.tw", "news.pts.org.tw", "www.voachinese.com",
            "cn.nytimes.com", "www.inside.com.tw", "technews.tw", "www.cool3c.com")
        val app = inst.targetContext.applicationContext as Pocket
        val items = app.shelf.articles().first().filter { it.url?.toHttpUrlOrNull()?.host in hosts }
            .distinctBy { it.url!!.toHttpUrlOrNull()!!.host }
        var ok = 0
        for (item in items) {
            val url = item.url!!
            val host = url.toHttpUrlOrNull()!!.host
            val start = android.os.SystemClock.elapsedRealtime()
            val result = try {
                val page = readArticle(articleCall(url), item.title)
                val size = page.text.substringAfter("\n\n").length
                assertTrue(size >= 30)
                ok++
                "chars=$size links=${page.links.size}"
            } catch (e: java.io.IOException) {
                if (e is ArticleError) e.message else e.javaClass.simpleName
            }
            val elapsed = android.os.SystemClock.elapsedRealtime() - start
            inst.sendStatus(0, Bundle().apply { putString("stream", "$host $result timeMs=$elapsed\n") })
        }
        assertTrue("No readable articles", ok > 0)
    }
}
