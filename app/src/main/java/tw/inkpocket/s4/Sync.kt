package tw.inkpocket.s4

import android.net.ConnectivityManager
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import okhttp3.*
import java.io.*
import java.time.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

// Media3 and downloads use the same redirect limits as subscriptions.
val secureClient = OkHttpClient.Builder()
    .followRedirects(false).followSslRedirects(false)
    .connectTimeout(10, TimeUnit.SECONDS).readTimeout(18, TimeUnit.SECONDS)
    .addInterceptor { chain ->
        var req = chain.request()
        require(req.url.isHttps)
        var response = chain.proceed(req)
        var hops = 0
        while (response.isRedirect) {
            val dest = response.header("Location")?.let { req.url.resolve(it) }
            response.close()
            if (++hops > 4 || dest == null || https(dest.toString()) == null) throw IOException("重新導向失敗")
            req = req.newBuilder().url(dest).removeHeader("If-None-Match").build()
            response = chain.proceed(req)
        }
        response
    }.build()

data class Payload(val bytes: ByteArray?, val tag: String?)
data class Subscription(val data: ParsedFeed?, val tag: String?)
fun interface Transport {
    fun fetch(url: String, tag: String?): Payload
    fun subscription(feed: Feed): Subscription {
        val payload = fetch(feed.url, feed.etag)
        return Subscription(payload.bytes?.let {
            if (feed.kind == AUDIO) parsePodcast(feed.id, it.inputStream())
            else parseFeed(feed.id, it).traditionalNews()
        }, payload.tag)
    }
}
class Web(base: OkHttpClient? = null) : Transport {
    private val client by lazy { (base ?: secureClient).newBuilder().callTimeout(30, TimeUnit.SECONDS).build() }
    override fun fetch(url: String, tag: String?) =
        read(url, tag) { stream, etag -> Payload(stream?.limited(2097152), etag) }

    override fun subscription(feed: Feed): Subscription {
        if (feed.kind != AUDIO) return super.subscription(feed)
        return read(feed.url, feed.etag) { stream, etag ->
            Subscription(stream?.let { parsePodcast(feed.id, it) }, etag)
        }
    }

    private fun <T> read(url: String, tag: String?, parse: (InputStream?, String?) -> T): T {
        val req = Request.Builder().url(requireNotNull(https(url))).apply {
            if (tag != null) header("If-None-Match", tag)
        }.build()
        client.newCall(req).execute().use {
            if (it.code == 304 && tag != null) return parse(null, tag)
            if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
            return parse(it.body!!.byteStream(), it.header("ETag"))
        }
    }
}

class SyncCoordinator(private val app: Pocket, private val transport: Transport = Web(), private val db: Shelf = app.shelf,
                      private val online: () -> Boolean = {
                          app.getSystemService(ConnectivityManager::class.java).activeNetwork != null
                      }) {
    internal var clock: () -> Long = System::currentTimeMillis
    private val gate = Mutex()
    private val sourcesChanged = java.util.concurrent.atomic.AtomicBoolean()
    private val retry = ConcurrentHashMap<String, Pair<Long, Long>>()
    val busy = MutableStateFlow(false)
    fun request(manual: Boolean = false) = app.scope.launch { refresh(manual) }

    // A second checkbox can be tapped while an earlier source is downloading.
    fun subscriptionsChanged() {
        sourcesChanged.set(true)
        request()
    }

    suspend fun refresh(manual: Boolean = false) {
        if (!gate.tryLock()) {
            if (manual) app.message.emit("同步中，請稍後再試")
            return
        }
        try {
            sourcesChanged.set(false)
            val prefs = app.preferences.data.first()
            if (!manual && prefs.offlineMode) return
            if (!online()) {
                if (manual) app.message.emit("目前離線，保留上次資料")
                return
            }
            val now = clock()
            var failures = 0
            suspend fun update(id: String, last: Long?, ttl: Long, work: suspend () -> Unit) {
                if (!manual) {
                    val current = app.preferences.data.first()
                    if (current.offlineMode || now < (retry[id]?.first ?: 0)) return
                    if (!sourceDue(now, last, ttl, current.mode)) return
                }
                busy.value = true
                try {
                    work()
                    retry.remove(id)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    val delay = ((retry[id]?.second ?: 30000L) * 2).coerceAtMost(HOUR)
                    retry[id] = now + delay to delay
                    failures++
                }
            }
            val loc = prefs[locationKey] ?: TAIPEI
            update(loc, db.weather(loc).first()?.fetchedAt, 3 * HOUR) {
                val (_, lat, lon, zone) = loc.split('|')
                val url = HttpUrl.Builder().scheme("https").host("api.open-meteo.com").addPathSegments("v1/forecast")
                    .addQueryParameter("latitude", lat).addQueryParameter("longitude", lon)
                    .addQueryParameter("timezone", zone).addQueryParameter("forecast_days", "7")
                    .addQueryParameter("current", "temperature_2m,apparent_temperature,weather_code,wind_speed_10m")
                    .addQueryParameter("hourly", "precipitation_probability,temperature_2m")
                    .addQueryParameter("daily", "temperature_2m_max,temperature_2m_min,weather_code").build()
                val raw = transport.fetch(url.toString(), null).bytes!!.decodeToString()
                val data = weather(raw)
                val start = data.current.toInstant().toEpochMilli()
                db.replace(Forecast(loc, start, data.zone.id, data.temp, data.next(now)?.peak,
                    now, minOf(start, now) + 3 * HOUR, raw))
            }
            sourcesChanged.set(false)
            for (feed in db.feeds().first().filter { it.enabled }) {
                update(feed.id, feed.lastSuccess.takeIf { it > 0 }, HOUR) {
                    val response = transport.subscription(feed)
                    if (response.data == null) db.success(feed.id, feed.url, feed.title, response.tag, now)
                    else db.import(feed, response.data, response.tag, now)
                }
            }
            if (failures > 0) app.message.emit("$failures 個來源更新失敗，保留上次資料")
            else if (manual) app.message.emit("同步完成")
        } finally {
            busy.value = false
            gate.unlock()
            if (sourcesChanged.getAndSet(false)) request()
        }
    }
}

class SpaceError : IOException()
fun storeAudio(input: InputStream, target: File, expected: Long, space: () -> Long = { target.parentFile!!.usableSpace }) {
    val part = File(target.path + ".part")
    val reserve = 8L * 1024 * 1024
    try {
        if (expected > space() - reserve) throw SpaceError()
        val buf = ByteArray(65536)
        var size = 0L
        part.outputStream().use { output ->
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                if (space() < reserve + n) throw SpaceError()
                output.write(buf, 0, n)
                size += n
            }
            output.fd.sync()
        }
        check(size > 0 && (expected < 0 || expected == size))
        check(part.renameTo(target))
    } finally { part.delete() }
}

class Downloads(private val app: Pocket, private val client: OkHttpClient? = null,
                private val dir: File = File(app.filesDir, "audio"), private val db: Shelf = app.shelf) {
    private val queue = Channel<Episode>(Channel.UNLIMITED)
    private val pending = ConcurrentHashMap.newKeySet<String>()
    fun start() = app.scope.launch {
        dir.mkdirs()
        dir.listFiles()?.filter { it.extension == "part" }?.forEach { it.delete() }
        db.interrupted()
        for (episode in queue) {
            val target = File(dir, UUID.randomUUID().toString())
            try {
                if (db.download(episode.feedId, episode.stableId, "下載中", null) == 0) continue
                val req = Request.Builder().url(requireNotNull(https(episode.enclosure))).build()
                (client ?: secureClient).newCall(req).execute().use { result ->
                    check(result.code == 200)
                    val body = result.body!!
                    check(body.contentType()?.type != "text")
                    storeAudio(body.byteStream(), target, body.contentLength())
                }
                if (db.download(episode.feedId, episode.stableId, "已下載", target.path) == 0) target.delete()
            } catch (e: Exception) {
                val msg = if (e is SpaceError || dir.usableSpace < 8388608) "空間不足" else "下載失敗"
                db.download(episode.feedId, episode.stableId, msg, null)
                app.message.emit("$msg，請重試")
            } finally { pending.remove(episode.key) }
        }
    }
    suspend fun removeAudio(e: Episode, ended: Boolean) = withContext(Dispatchers.IO) {
        val path = e.localFile
        if (path != null) {
            // A stale UI event must never remove a replacement download or any other app files.
            val file = File(path)
            val removed = runCatching {
                file.canonicalFile.parentFile == dir.canonicalFile &&
                    (!file.exists() || (file.isFile && file.delete()))
            }.getOrDefault(false)
            if (!removed) {
                app.message.emit("無法刪除音檔，請從已下載清單重試")
                return@withContext
            }
        }
        if (db.clearFile(e.feedId, e.stableId, path, ended) == 1 && path != null)
            app.message.emit(if (ended) "已播完，已刪除本機音檔" else "已刪除本機音檔")
    }

    fun enqueue(e: Episode) {
        if (e.localFile?.let { File(it).isFile } == true || !pending.add(e.key)) return
        app.scope.launch {
            db.download(e.feedId, e.stableId, "等候中", null)
            queue.send(e)
        }
    }
}
