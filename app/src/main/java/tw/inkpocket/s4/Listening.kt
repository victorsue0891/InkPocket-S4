package tw.inkpocket.s4

import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.widget.*
import androidx.media3.common.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.io.File

const val EPISODES = "單集"

fun MainActivity.listeningTabs() {
    body.add(row().apply {
        fill(button("Podcast", screen == AUDIO, 15) { go(AUDIO) })
        fill(button(RADIO, screen == RADIO, 15) { go(RADIO) })
    }, barDp)
}

fun MainActivity.timerText() = if (data.timer > 0)
    "剩${((data.timer - SystemClock.elapsedRealtime() + 59999) / 60000).coerceAtLeast(0)}分"
else if (large) "定時" else "定時停止"

fun MainActivity.chooseTimer() {
    val mins = listOf(0, 15, 30, 60)
    choose("定時停止", listOf("關閉", "15 分鐘", "30 分鐘", "60 分鐘")) {
        app.timer.value = if (it == 0) 0L else SystemClock.elapsedRealtime() + mins[it] * 60000L
    }
}

fun MainActivity.podcasts() {
    heading("接著聽", FEEDS) { go(FEEDS) }
    listeningTabs()
    fun browse(show: Feed? = null, downloaded: Boolean = false) {
        showId = show?.id
        localOnly = downloaded
        go(EPISODES)
    }
    controls("全部單集" to { browse() }, "已下載" to { browse(downloaded = true) })
    val shows = data.feeds.filter { it.kind == AUDIO && it.enabled }.sortedBy { f ->
        podcastSources.values.indexOf(f.url).takeIf { it >= 0 } ?: Int.MAX_VALUE
    }
    list(shows, "尚無節目\n點「訂閱」新增 Podcast", rows) { show ->
        val stats = data.shows[show.id]
        val detail = when {
            show.lastSuccess == 0L -> "等待同步"
            stats == null -> "暫無可播放單集"
            else -> "${stats.total} 集　最新 ${timestamp(stats.latest).take(5)}"
        }
        item(show.title, detail) { browse(show) }
    }
}

fun MainActivity.episodeList() {
    val sources = data.feeds.associateBy { it.id }
    val title = if (localOnly) "已下載" else sources[showId]?.title ?: "全部單集"
    heading(title)
    val q = EpisodePage(showId, localOnly, page, rows)
    val current = vm.audioPage.value
    if (current?.first != q || vm.audioQuery.value == null) vm.audioQuery.value = q
    val episodes = current?.takeIf { it.first == q }?.second
    if (episodes == null) {
        body.fill(label("讀取單集…", align = CENTER))
        return
    }
    if (episodes.isEmpty() && page > 0) {
        page = 0
        vm.audioQuery.value = q.copy(page = 0)
        return
    }
    val slot = column()
    body.fill(slot)
    if (episodes.isEmpty()) slot.fill(label(if (localOnly) "尚未下載單集" else "暫無單集，請從訂閱頁更新", lines = 3, align = CENTER))
    for (e in episodes.take(rows)) {
        slot.rule()
        val info = if (showId == null) sources[e.feedId]?.title.orEmpty() else timestamp(e.publishedAt).take(5)
        val status = e.state.ifBlank { if (e.positionMs > 0) "續聽" else "串流" }
        val detail = if (e.positionMs > 0) progress(e) else info
        slot.fill(item(e.title, "$status  $detail", 2) { showPlayer(e) })
    }
    if (episodes.size in 1 until rows) slot.add(View(this), 0, (rows - episodes.size).toFloat())
    if (page > 0 || episodes.size > rows) pager(episodes.size > rows) { delta ->
        // Keep the current page on e-paper until the requested rows are ready.
        vm.audioQuery.value = q.copy(page = q.page + delta)
    }
}
fun MainActivity.showPlayer(e: Episode) {
    episode = e
    go(PLAYER)
}

private fun clock(ms: Long) = if (ms < 0) "—" else "%d:%02d".format(ms / 60000, ms / 1000 % 60)
fun MainActivity.progress(e: Episode): String {
    val player = controller?.takeIf { it.currentMediaItem?.mediaId == e.key }
    val pos = if (player?.playbackState == Player.STATE_ENDED) 0 else player?.currentPosition ?: e.positionMs
    val duration = player?.duration?.takeIf { it > 0 } ?: e.durationMs
    return clock(pos) + " / " + if (duration <= 0) "—" else clock(duration)
}

fun MainActivity.play(e: Episode) {
    val player = controller ?: return connectPlayer { play(e) }
    val file = e.localFile?.let(::File)?.takeIf { it.isFile }
    if (player.currentMediaItem?.mediaId == e.key && player.playWhenReady &&
        player.playbackState != Player.STATE_ENDED && player.playerError == null) {
        player.pause()
        return
    }
    fun start() {
        val uri = if (file != null) Uri.fromFile(file) else Uri.parse(e.enclosure)
        val item = MediaItem.Builder().setMediaId(e.key).setUri(uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(e.title)
                .setArtist(data.feeds.find { it.id == e.feedId }?.title).build()).build()
        val pos = if (player.currentMediaItem?.mediaId == e.key) {
            if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition
        } else e.positionMs
        player.setMediaItem(item, pos)
        player.prepare()
        player.play()
    }
    if (file == null && data.pocket) confirm("口袋模式中，仍要連線串流？") { start() } else start()
}

fun MainActivity.player() {
    val initial = episode ?: return
    vm.selectedId.value = initial.key
    val e = vm.selection.value?.takeIf { it.key == initial.key } ?: initial
    val p = controller
    val active = p?.currentMediaItem?.mediaId == e.key
    val speed = p?.playbackParameters?.speed ?: 1f
    heading(e.state.ifBlank { "線上串流" })
    val show = data.feeds.find { it.id == e.feedId }?.title.orEmpty()
    textPages("$show\n${e.title}", (if (large) 4 else 5) * barDp + 3)
    body.add(label(progress(e).replace(" / ", "/"), 18, true, align = CENTER), barDp)
    fun seek(delta: Long) {
        if (p == null || !active || p.duration <= 0) toast("請先播放有長度資訊的節目")
        else p.seekTo(seekMs(p.currentPosition, delta, p.duration))
    }
    controls("−15秒" to { seek(-15000) }, (if (active && p?.isPlaying == true) "暫停" else "播放") to {
        play(e)
    }, "+30秒" to { seek(30000) })
    body.rule()
    controls("$speed ×" to {
        if (currentRadio != null) toast("請先播放 Podcast 再調整速度")
        else connectPlayer { it.setPlaybackSpeed(if (speed >= 2) 1f else speed + 0.25f) }
    }, timerText() to { chooseTimer() })
    body.rule()
    val local = e.localFile?.let { File(it).isFile } == true
    val downloading = e.state == "等候中" || e.state == "下載中"
    val action = when {
        local -> if (large) "刪除音檔" else "刪除音檔｜播完自刪"
        downloading -> e.state
        else -> if (large) "下載單集" else "下載單集｜播完自刪"
    }
    val download = button(action, sp = 15) {
        if (local) {
            confirm("刪除此集的本機音檔？保留收聽進度和節目資料。") {
                if (controller?.currentMediaItem?.mediaId == e.key) {
                    controller?.pause()
                    controller?.clearMediaItems()
                }
                lifecycleScope.launch { app.downloads.removeAudio(e, ended = false) }
            }
        } else if (!downloading) {
            val prompt = if (data.pocket) "口袋模式中，仍要連線下載？" else "下載此集供離線播放？"
            confirm("$prompt\n播完後會自動刪除音檔。") { app.downloads.enqueue(e) }
        }
    }
    val read = button(if (large) "小說" else "回到小說", true) { data.latest?.let { open(it) } ?: go(BOOKS) }
    if (large) body.add(row().apply { fill(download); add(read, 110) }, barDp)
    else {
        body.add(download, barDp)
        body.add(read, barDp)
    }
}
