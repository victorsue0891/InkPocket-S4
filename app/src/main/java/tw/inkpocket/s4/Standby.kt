package tw.inkpocket.s4

import android.app.Dialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.ImageView
import androidx.annotation.RequiresApi
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*

internal val idleSeconds = intPreferencesKey("standbySeconds")
internal const val DIM_AFTER = 90
internal const val DEFAULT_STANDBY = 150
private val delays = listOf(0, DIM_AFTER, 120, DEFAULT_STANDBY)

// Older versions stored 30 or 60 directly. Preserve disabled and custom 120 s settings.
internal fun standbySeconds(saved: Int?) = when (saved) {
    30 -> DIM_AFTER
    null, 60 -> DEFAULT_STANDBY
    else -> saved.takeIf { it in delays } ?: DEFAULT_STANDBY
}

private val keepStandby = booleanPreferencesKey("standbyKeepDisplay")

internal sealed class StandbyCard {
    data class Reading(val title: String, val author: String, val book: Book?) : StandbyCard()
    data class Podcast(val channel: String, val title: String) : StandbyCard()
    data class Radio(val name: String) : StandbyCard()
}

internal fun standbyCard(data: HomeData, playing: Boolean, id: String?, title: String?, artist: String?): StandbyCard {
    if (playing && id != null) {
        if (id.isStationId()) return StandbyCard.Radio(title?.takeIf { it.isNotBlank() } ?: RADIO)
        if ('/' in id) {
            val channel = data.feeds.find { it.id == id.substringBefore('/') }?.title?.takeIf { it.isNotBlank() }
                ?: artist?.takeIf { it.isNotBlank() } ?: "Podcast"
            return StandbyCard.Podcast(channel, title?.takeIf { it.isNotBlank() } ?: "未命名單集")
        }
    }
    val book = data.latest?.takeIf { it.lastOpenedAt > 0 }
        ?: return StandbyCard.Reading("墨間", "", null)
    return StandbyCard.Reading(book.displayTitle, book.displayAuthor, book)
}

// Use the granted tree for the older MediaStore records. Open just this EPUB,
// with the same bounded parser as import. A revoked grant still allows a cached cover.
internal suspend fun Pocket.panelCover(book: Book): Bitmap? = withContext(Dispatchers.IO) {
    val image = if (book.mime == EPUB) try {
        val resolver = contentResolver
        val uri = resolver.epubSource(book)
        uri?.let { epub { requireNotNull(resolver.openInputStream(it)) }.image }
    } catch (_: Exception) { null } else null
    val full = image?.let { bytes ->
        val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opt)
        if (opt.outWidth !in 1..8192 || opt.outHeight !in 1..8192) return@let null
        while (maxOf(opt.outWidth, opt.outHeight) / opt.inSampleSize > 1500) opt.inSampleSize *= 2
        opt.inJustDecodeBounds = false
        opt.inPreferredConfig = Bitmap.Config.RGB_565
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opt)
    }
    full ?: book.coverKey?.let { books.cover(it) }
}

internal class Standby(private val a: MainActivity) {
    private var timer: Job? = null
    internal val countingDown get() = timer?.isActive == true
    private var drawing: Job? = null
    private var dialog: Dialog? = null
    private var image: ImageView? = null
    private var current: StandbyCard? = null
    private var idleConfig: Triple<Int, Boolean, Boolean>? = null
    val showing = kotlinx.coroutines.flow.MutableStateFlow(false)
    val visible get() = showing.value
    private val delaySeconds get() = standbySeconds(a.data.settings[idleSeconds])
    private fun config() = Triple(delaySeconds, a.data.settings.smart,
        !a.data.scanning && a.screen in listOf(HOME, BOOKS, AUDIO, PLAYER, RADIO, EPISODES))
    private fun ready() = a.lifecycle.currentState == Lifecycle.State.RESUMED &&
        a.hasWindowFocus() && !visible

    fun interact() {
        timer?.cancel()
        val conditions = config()
        idleConfig = conditions
        val (seconds, smart, eligible) = conditions
        if (visible) return
        a.window.screenLevel(if (a.hasWindowFocus()) a.power.activeLight() else -1f)
        if (seconds <= 0 || !eligible || !a.hasWindowFocus()) return
        timer = a.lifecycleScope.launch {
            if (smart && seconds > DIM_AFTER) {
                delay(DIM_AFTER * 1000L)
                if (!ready()) return@launch
                a.window.screenLevel(a.power.activeLight(true))
                delay((seconds - DIM_AFTER) * 1000L)
            } else delay(seconds * 1000L)
            if (ready() && config() == conditions) show()
        }
    }

    fun stop() {
        timer?.cancel()
        dialog?.dismiss()
    }

    private var cached: Pair<StandbyCard.Reading, Bitmap>? = null
    fun trim() { cached = null }

    internal fun card(): StandbyCard {
        val p = a.controller
        val item = p?.currentMediaItem
        val meta = item?.mediaMetadata
        return standbyCard(a.data, p?.isPlaying == true, item?.mediaId,
            meta?.title?.toString(), meta?.artist?.toString())
    }

    private suspend fun picture(card: StandbyCard) = withContext(Dispatchers.Default) {
        val book = (card as? StandbyCard.Reading)?.book
        val cover = try { book?.let { a.app.panelCover(it) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        ensureActive()
        StandbyArt.render(card, cover)
    }

    fun refresh() {
        if (config() != idleConfig) interact()
        val view = image ?: return
        val next = card()
        if (current == next) return
        current = next
        drawing?.cancel()
        drawing = a.lifecycleScope.launch {
            val bitmap = cached?.takeIf { it.first == next }?.second ?: picture(next)
            if (view === image && current == next) {
                if (next is StandbyCard.Reading) cached = next to bitmap
                view.setImageBitmap(bitmap)
            }
        }
    }

    fun show() {
        if (visible || a.isDestroyed || a.isFinishing || !a.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        timer?.cancel()
        val panel = Dialog(a, android.R.style.Theme_Material_Light_NoActionBar_Fullscreen)
        val view = ImageView(a).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(PAPER)
            contentDescription = "點一下離開待機畫面"
            setOnClickListener { panel.dismiss() }
        }
        image = view
        dialog = panel
        panel.setContentView(view)
        // S4 treats 0 as no override and restores the global brightness.
        if (a.data.settings.smart) panel.window?.screenLevel(0.035433073f)
        else panel.window?.screenLevel(a.power.activeLight())
        showing.value = true
        a.vm.showList.value = false
        if (a.data.settings[keepStandby] == true)
            panel.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        panel.setOnKeyListener { _, key, event ->
            if (a.keys.direction(key) == 0 && key != KeyEvent.KEYCODE_DPAD_CENTER) false
            else {
                if (event.action == KeyEvent.ACTION_UP) panel.dismiss()
                true
            }
        }
        panel.setOnDismissListener {
            if (dialog === panel) {
                drawing?.cancel()
                view.setImageDrawable(null)
                current = null
                dialog = null
                image = null
                showing.value = false
                if (a.lifecycle.currentState == Lifecycle.State.RESUMED) {
                    interact()
                    a.draw()
                }
            }
        }
        panel.show()
        refresh()
    }

    fun settings() {
        val after = if (delaySeconds == 0) "關" else "$delaySeconds 秒"
        val keep = a.data.settings[keepStandby] == true
        val choices = mutableListOf("立即顯示", "閒置顯示　$after", "保持顯示　" + if (keep) "開" else "關")
        if (Build.VERSION.SDK_INT >= 29) choices.add("匯出原廠休眠圖")
        a.choose("待機畫面", choices) { i ->
            when (i) {
                0 -> show()
                1 -> a.choose("閒置多久後顯示", delays.map { if (it == 0) "關閉" else "$it 秒" }) { choice ->
                    a.vm.change { it[idleSeconds] = delays[choice] }
                }
                2 -> if (keep) a.vm.change { it[keepStandby] = false } else
                    a.confirm("顯示待機圖時保持螢幕開啟，會增加耗電。按電源鍵仍進入原廠休眠。要開啟嗎？") {
                        a.vm.change { it[keepStandby] = true }
                    }
                3 -> if (Build.VERSION.SDK_INT >= 29) export()
            }
        }
    }

    @RequiresApi(29)
    private fun export() {
        val source = card()
        a.confirm("將目前內容存成一張公開的圖片。請在原廠選「锁屏壁纸 → 壁纸类型 → 自定义壁纸」套用。休眠圖不會自動更新。") {
            a.lifecycleScope.launch {
                try {
                    val bitmap = picture(source)
                    withContext(Dispatchers.IO) { a.app.saveStandby(bitmap) }
                    if (a.lifecycle.currentState == Lifecycle.State.RESUMED)
                        a.external(Intent(Intent.ACTION_MAIN).setClassName("com.wetao.wallpaper", "com.wetao.wallpaper.MainActivity")) {
                            a.showInfo("已存入 Pictures，請在系統桌布設定選取。")
                        }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { a.toast("無法儲存圖片，請檢查剩餘空間") }
            }
        }
    }
}

@RequiresApi(29)
internal fun Pocket.saveStandby(bitmap: Bitmap): Uri {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "InkPocket-" + System.currentTimeMillis() + ".jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = requireNotNull(contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    try {
        requireNotNull(contentResolver.openOutputStream(uri)).use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out))
        }
        val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        check(contentResolver.update(uri, done, null, null) == 1)
        return uri
    } catch (e: Exception) {
        runCatching { contentResolver.delete(uri, null, null) }
        throw e
    }
}
