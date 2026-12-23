package tw.inkpocket.s4

import android.view.*
import android.widget.*
import androidx.core.view.descendants
import androidx.datastore.preferences.core.preferencesOf
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LayoutTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    @Test fun ninetyPercentOfV14OnS4() {
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            inst.waitForIdleSync()
            scene.onActivity { a ->
                val scale = a.resources.displayMetrics.scaledDensity
                for (sp in listOf(12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 26)) {
                    assertEquals(2 * sp * 0.9f * scale, a.label("測試", sp).textSize, 0.1f)
                }
                assertEquals(28.8f * scale, a.button("測試") {}.textSize, 0.1f)
                a.go(BOOKS)
            }
            inst.waitForIdleSync()
            scene.onActivity { a ->
                val all = (a.window.decorView as ViewGroup).descendants.filterIsInstance<TextView>().toList()
                val scale = a.resources.displayMetrics.scaledDensity
                assertEquals(36f * scale, all.first { it.text == "我的書架" }.textSize, 0.1f)
                for (name in mainTabs) {
                    val tab = all.first { it.text == name }
                    assertEquals(27f * scale, tab.textSize, 0.1f)
                    assertEquals(name, 0, tab.layout.getEllipsisCount(0))
                }
            }
        }
    }

    @Test fun largeTextAndPaging() {
        val book = Book("sample", "1", "content://synthetic/1", "測試長書名".repeat(10), "作者", EPUB, 1, 1,
            lastOpenedAt = 1)
        val article = Entry("sample","x", "長標題".repeat(12), "https://example.invalid", "分頁段落文字".repeat(80), null)
        val daily = HomeData(latest = book, news = listOf(article, article.copy(stableId = "y")))
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            val clips = linkedSetOf<String>()
            fun validate() {
                for (i in 0..50) {
                    inst.waitForIdleSync()
                    var ready = false
                    scene.onActivity { ready = it.body.isLaidOut && !it.body.isLayoutRequested }
                    if (ready) break
                    Thread.sleep(30)
                }
                scene.onActivity { a ->
                    assertEquals(1.3f, a.resources.configuration.fontScale, 0.01f)
                    val texts = (a.window.decorView as ViewGroup).descendants.filterIsInstance<TextView>().filter { it.isShown }.toList()
                    for (v in texts) {
                        val info = "${a.screen} ${v.text.take(14)} (${v.width}x${v.height})"
                        assertTrue("small font $info", v.textSize >= 21.6f * a.resources.displayMetrics.scaledDensity - 0.1f)
                        if (v.layout.height > v.height + 1) clips.add("$info layout=${v.layout.height}")
                        if (v.isClickable) {
                            assertTrue("touch height: ${v.text}", v.height >= a.dp(48))
                            assertTrue("touch width: ${v.text}", v.width >= a.dp(48))
                        }
                        if (v.text.startsWith("繼續閱讀") || v.text == "返回" || v.text == "下一頁") {
                            assertTrue("clipped ${v.text}", v.layout.height <= v.height + 1)
                            assertEquals(0, v.layout.getEllipsisCount(0))
                        }
                    }
                    if (a.screen == HOME) {
                        val cta = texts.first { it.text.startsWith("繼續閱讀") }
                        val visible = android.graphics.Rect()
                        assertTrue(cta.getLocalVisibleRect(visible))
                        assertTrue("focus=${a.data.settings[focusKey]} CTA $visible height=${cta.height}", visible.height() >= a.dp(48) - 1)
                    }
                }
            }
            scene.onActivity { it.preview = daily; it.go(HOME) }
            validate()
            scene.onActivity { it.preview = daily.copy(settings = preferencesOf(focusKey to true)); it.draw() }
            validate()
            scene.onActivity { it.article = article; it.go(STORY) }
            validate()
            scene.onActivity { a ->
                assertTrue(a.onKeyDown(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)))
                assertEquals(1, a.page)
            }
            validate()
            scene.onActivity { a ->
                a.onBackPressedDispatcher.onBackPressed()
                assertEquals(HOME, a.screen)
                a.go(MORE)
            }
            validate()
            scene.onActivity {
                val sources = catalog.filter { source -> source.default }.map { source ->
                    Feed(source.name, NEWS, source.name, source.url)
                }
                it.preview = daily.copy(feeds = sources, news = List(8) { i -> article.copy(stableId = "$i") })
                it.go(NEWS)
            }
            validate()
            scene.onActivity { it.go(FILTERS) }
            validate()
            scene.onActivity { it.go(CATALOG) }
            validate()
            scene.onActivity { it.go(QUOTAS) }
            validate()
            for (screen in listOf(IMPORT, RECOVER, FEEDS, BOOKS, AUDIO, RADIO, DETAILS, WEATHER, PLAYER)) {
                scene.onActivity {
                    it.selected = book
                    it.episode = Episode("id", "sample", "長標題".repeat(30), "https://example.invalid", 4000000)
                    it.go(screen)
                }
                validate()
            }
            assertTrue("vertical clipping: $clips", clips.isEmpty())
        }
    }
}
