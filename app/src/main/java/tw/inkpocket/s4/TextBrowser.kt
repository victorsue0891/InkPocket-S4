package tw.inkpocket.s4

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import okhttp3.Call
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.ArrayDeque

/** A single foreground request, with a short, memory-only trail for links inside an article. */
internal class TextBrowser(private val a: MainActivity, private val newCall: (String) -> Call = { articleCall(it) }) {
    private val trail = ArrayDeque<Pair<WebArticle, Int>>()
    private var target = ArticleLink("", "")
    private var current: WebArticle? = null
    private var error: String? = null
    private var job: Job? = null
    private var call: Call? = null

    fun open(url: String, title: String) {
        fun start() {
            clear()
            load(ArticleLink(url, title))
        }
        if (a.data.pocket) a.confirm("目前已暫停同步。要連線讀取這篇原文嗎？") { start() }
        else start()
    }

    private fun load(link: ArticleLink) {
        target = link
        current = null
        error = null
        a.go(ORIGINAL)
        job = a.lifecycleScope.launch {
            try {
                val request = newCall(link.url)
                call = request
                current = withContext(Dispatchers.IO) { readArticle(request, link.label) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                error = when (e) {
                    is ArticleError -> e.message
                    is UnknownHostException -> "無法連線，請檢查 Wi-Fi。"
                    is InterruptedIOException -> "連線逾時，請稍後再試。"
                    else -> "無法讀取網頁，請檢查連線或稍後再試。"
                }
                // A full RSS content field belongs only to the top-level story, never a child link.
                val story = a.article
                if (trail.isEmpty() && story != null && story.url == link.url &&
                    story.contentType == "來源內文" && story.text.isNotBlank()) {
                    current = WebArticle(link.url, "$error\n改讀 RSS 內文。\n\n${story.title}\n${story.text}", emptyList())
                }
            }
            call = null
            a.draw()
        }
    }

    private fun stop() {
        job?.cancel()
        job = null
        call?.cancel()
        call = null
        current = null
        error = null
    }

    fun clear() {
        stop()
        trail.clear()
        target = ArticleLink("", "")
    }

    fun back(): Boolean {
        if (trail.isEmpty()) {
            clear()
            return false
        }
        stop()
        val (article, page) = trail.removeLast()
        current = article
        a.page = page
        a.draw()
        return true
    }

    fun render() = with(a) {
        val article = current
        if (article == null) {
            heading(if (error == null) "讀取原文" else "無法開啟")
            val message = error ?: "正在載入文字…"
            body.fill(label("${target.host}\n\n$message", 15, lines = 7, align = CENTER))
            if (error != null) controls("重試" to { load(target) }, "複製網址" to { copyLink(target.url) })
            return@with
        }
        readingHeader(when {
            error != null -> if (large) "RSS" else "訂閱內文"
            large -> "原文"
            else -> ORIGINAL
        })
        textPages(article.display, barDp)
        if (power.focused) return@with
        val copy = "複製網址" to { copyLink(article.url) }
        if (error != null) controls("重試" to { load(target) }, copy)
        else if (article.links.isEmpty()) controls(copy)
        else controls("文中連結" to {
            choose("文中連結", article.links.map { "${it.label}\n${it.host}" }) { index ->
                if (trail.size == 5) trail.removeFirst()
                trail.addLast(article to page)
                load(article.links[index].copy(label = ""))
            }
        }, copy)
    }
}
