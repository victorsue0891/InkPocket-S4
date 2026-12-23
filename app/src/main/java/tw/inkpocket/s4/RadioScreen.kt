package tw.inkpocket.s4

import androidx.datastore.preferences.core.edit
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

fun Player.startStation(station: Station) {
    val media = MediaItem.Builder().setMediaId(station.mediaId).setUri(station.url)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(station.name)
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION).build()).build()
    setPlaybackSpeed(1f)
    setMediaItem(media)
    prepare()
    play()
}

fun Player.stopRadio() {
    if (!currentMediaItem?.mediaId.isStationId()) return
    pause()
    stop()
    clearMediaItems()
}

val MainActivity.currentRadio: Station? get() {
    val id = controller?.currentMediaItem?.mediaId ?: return null
    if (!id.isStationId()) return null
    return data.settings.stations().find { it.mediaId == id }
}

val MainActivity.radioStatus get() = when {
    controller?.isPlaying == true -> "播放中"
    controller?.playWhenReady != true -> "已暫停"
    app.radioRetry.value -> "重連中"
    else -> "連線中"
}

fun MainActivity.stopStation() {
    val player = controller ?: return
    if (!player.currentMediaItem?.mediaId.isStationId()) return
    player.stopRadio()
    app.timer.value = 0
}

private fun MainActivity.tune(station: Station) {
    if (currentRadio == station && controller?.playWhenReady == true) return stopStation()
    fun start() = connectPlayer { it.startStation(station) }
    if (data.pocket) confirm("口袋模式中，仍要連線收聽電台？") { start() } else start()
}

private fun MainActivity.editStation(existing: Station? = null) {
    ask("電台名稱", "自訂電台", existing?.name.orEmpty()) { name ->
        ask("音訊直連網址", "HTTPS MP3 或 AAC", existing?.url.orEmpty(), uri = true) { url ->
            persistStation(name, url, existing)
        }
    }
}

fun MainActivity.persistStation(name: String, url: String, existing: Station? = null) = lifecycleScope.launch {
    try {
        val saved = app.preferences.edit { it.saveStation(name, url, existing?.id) }
        if (existing == null) {
            val added = saved.stations().last()
            // The preferences write and the combined home state can arrive in either order.
            val all = vm.data.first { added in it.settings.stations() }.settings.stations()
            if (screen == RADIO) {
                radioFavorites = false
                page = all.indexOf(added) / stationRows(all.size)
                draw()
            }
        } else if (currentRadio?.id == existing.id) stopStation()
        toast("已儲存電台")
    } catch (e: IllegalArgumentException) {
        toast(e.message ?: "請檢查名稱與網址")
    }
}

private fun MainActivity.manageStation(station: Station) {
    choose(station.name, listOf("編輯電台", "刪除電台")) { action ->
        if (action == 0) editStation(station)
        else confirm("刪除「${station.name}」？") {
            if (currentRadio == station) stopStation()
            vm.change { it.removeStation(station.id) }
        }
    }
}

private fun MainActivity.stationRows(size: Int): Int {
    val available = contentDp - headingDp - 2 * barDp - 3
    val rowDp = if (large) 60 else 50
    return (if (size * rowDp <= available) available / rowDp
        else (available - barDp - 2) / rowDp).coerceAtLeast(1)
}

fun MainActivity.radioScreen() {
    heading("接著聽", "新增") { editStation() }
    listeningTabs()
    val stars = data.settings[radioStars].orEmpty()
    val active = currentRadio
    val stations = data.settings.stations().filter { !radioFavorites || it.id in stars }
    list(stations, "尚未收藏電台\n點「全部」回到清單\n再點 ☆ 收藏", stationRows(stations.size)) { station ->
        val starred = station.id in stars
        val selected = active == station
        val status = if (selected) radioStatus else "▶"
        row().apply {
            add(button(if (starred) "★" else "☆", sp = 18) {
                vm.change { it.toggleStation(station.id) }
            }.apply { contentDescription = (if (starred) "取消收藏" else "收藏") + station.name }, 50)
            fill(row().apply {
                val color = if (selected) PAPER else INK
                fill(label(station.name, 15, true).apply { setTextColor(color) })
                add(label(status, 13, true, align = CENTER).apply { setTextColor(color) }, if (large) 98 else 78)
                action(station.name, selected) { tune(station) }
            })
            if (station !in presetStations) add(button("編", sp = 14) {
                manageStation(station)
            }.apply { contentDescription = "編輯" + station.name }, 48)
        }
    }
    body.rule(true)
    controls((if (radioFavorites) "全部" else "收藏") to {
        radioFavorites = !radioFavorites
        page = 0
        draw()
    }, "停止" to {
        if (currentRadio != null) stopStation() else toast("目前沒有播放電台")
    }, timerText() to { chooseTimer() })
}
