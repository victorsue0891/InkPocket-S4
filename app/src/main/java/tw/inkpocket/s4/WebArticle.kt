package tw.inkpocket.s4

import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal data class ArticleLink(val url: String, val label: String) {
    val host get() = url.toHttpUrlOrNull()?.host.orEmpty()
}
internal data class WebArticle(val url: String, val text: String, val links: List<ArticleLink>) {
    val display = url.toHttpUrlOrNull()?.host.orEmpty() + "\n" + text
}
internal class ArticleError(message: String) : IOException(message)

private const val MAX_HTML = 2 * 1024 * 1024
private const val MAX_TEXT = 60000
private val articleClient by lazy {
    secureClient.newBuilder().callTimeout(25, TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).filterNot {
                it.isAnyLocalAddress || it.isLoopbackAddress || it.isSiteLocalAddress ||
                    it.isLinkLocalAddress || it.isMulticastAddress || (it.address.size == 16 &&
                    (it.address[0].toInt() and 0xfe) == 0xfc)
            }.ifEmpty { throw UnknownHostException() }
        }).build()
}

// Some feeds still publish HTTP links. Upgrade before making the first request.
internal fun articleUrl(raw: String): String? {
    val url = raw.takeIf { it.length <= 8192 }?.toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return url.newBuilder().scheme("https").fragment(null).build().toString()
}

internal fun articleCall(url: String, client: OkHttpClient = articleClient): Call {
    val target = articleUrl(url) ?: throw ArticleError("這個網址無法安全開啟。")
    return client.newCall(Request.Builder().url(target)
        .header("Accept", "text/html,application/xhtml+xml,text/plain")
        .header("User-Agent", "InkPocket-S4/1.19")
        .build())
}

internal fun readArticle(call: Call, title: String): WebArticle = call.execute().use { response ->
    if (!response.isSuccessful) throw ArticleError(when (response.code) {
        401, 402, 403, 451 -> "網站限制存取或需要登入。"
        404, 410 -> "網站已移除這篇文章，或網址已變更。"
        429 -> "網站暫時限制請求，請稍後再試。"
        else -> "網站暫時無法讀取（HTTP ${response.code}）。"
    })
    val body = response.body ?: throw ArticleError("網站未回傳內容。")
    val type = body.contentType()
    val mime = type?.let { "${it.type}/${it.subtype}" }
    if (mime != null && mime !in listOf("text/plain", "text/html", "application/xhtml+xml"))
        throw ArticleError("這個連結不是文字網頁。")
    val bytes = try {
        body.byteStream().limited(MAX_HTML)
    } catch (_: IllegalArgumentException) {
        throw ArticleError("網頁超過 2 MB，無法載入。")
    }
    val url = response.request.url.toString()
    val charset = type?.charset()
    if (mime == "text/plain") articleText(url, title, bytes.toString(charset ?: Charsets.UTF_8), emptyList())
    else {
        val doc = Jsoup.parse(bytes.inputStream(), charset?.name(), url)
        val headline = title.ifBlank { doc.selectFirst("h1")?.text().orEmpty().ifBlank { doc.title() } }
        extractArticle(doc.body(), url, headline)
    }
}

private fun extractArticle(body: Element, url: String, title: String): WebArticle {
    // Read public HTML only. No script execution, subresource requests or embedded app state.
    body.select("script, style, noscript, template, svg, form, button, iframe, video, audio, object, " +
        "nav, header, footer, aside, figure, dialog, [hidden], [aria-hidden=true], [role=navigation], " +
        ".hidden, [style~=(?i)display\\s*:\\s*none], .ad, .ads, .advertisement, .related, .related-posts, .share, .share-list, " +
        ".comments, #comments, .newsletter, .social, .articleimg, .post-tags, .entry-footer, " +
        "[class*=visuallyHiddenText], [data-testid=consentBanner], [data-e2e=recommendations-heading], " +
        "[data-e2e=article-links-block]").remove()
    val root = body.selectFirst(".centralContent .paragraph, .post-article, #article-content .wsw, " +
        ".entry-content, .article-body, [itemprop=articleBody], .post-content")
        ?: body.selectFirst(".article-content, #article-content")
        ?: body.selectFirst("article, main, [role=main]") ?: body
    val blocks = root.select("p, h2, h3, h4, blockquote, pre, li, .article-paragraph")
    val lines = mutableListOf<String>()
    val links = linkedMapOf<String, ArticleLink>()
    fun collect(block: Element) {
        // HTML source indentation is not a paragraph break. Preserve explicit breaks.
        val value = if (block.normalName() == "pre" || block.selectFirst("br") != null)
            block.wholeText().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        else block.text()
        if (value.isBlank() || value == title || value == lines.lastOrNull()) return
        val anchors = block.select("a[href]")
        if (anchors.isNotEmpty() && anchors.joinToString("") { it.text() } == block.text()) return
        lines.add(value)
        for (a in anchors) {
            if (links.size >= 20) break
            val target = articleUrl(a.absUrl("href")) ?: continue
            val label = a.text().take(80)
            if (target != url && label.isNotBlank()) links.putIfAbsent(target, ArticleLink(target, label))
        }
    }
    if (blocks.isEmpty() && root !== body) {
        root.select("h1").remove()
        collect(root)
    } else {
        // Ignore lists of recommended headlines outside a dedicated article container.
        for (block in blocks) {
            if (block.children().any { it.normalName() in nestedBlocks }) continue
            if (root === body && block.normalName() != "p") continue
            collect(block)
        }
    }
    return articleText(url, title, lines.joinToString("\n"), links.values.toList())
}

private val nestedBlocks = setOf("p", "li", "ul", "ol", "blockquote")

private fun articleText(url: String, title: String, body: String, links: List<ArticleLink>): WebArticle {
    val prose = body.trim().replace("\r\n", "\n")
    if (prose.length < 30) throw ArticleError("找不到可閱讀的正文。網站可能需要登入或執行程式。")
    if (prose.length > MAX_TEXT) throw ArticleError("文章過長，無法在本機排版。")
    val text = listOf(title.take(512), prose).filter { it.isNotBlank() }.joinToString("\n\n")
    return WebArticle(url, NewsChinese.convert(text), links.map { it.copy(label = NewsChinese.convert(it.label)) })
}
