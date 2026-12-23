package tw.inkpocket.s4

import android.content.ComponentName
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.*
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

class AudioTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Pocket
    private val db = app.shelf
    private val id = "instrumentation-audio"
    private val dir = File(app.cacheDir, id)
    private val downloaded = File(app.filesDir, "audio/$id.wav")
    private lateinit var controller: MediaController
    private fun main(block: () -> Unit) = inst.runOnMainSync(block)
    private fun wav(seconds: Int): File {
        val file = File(dir, "silence.wav")
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + 8000 * seconds).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(8000).putShort(1).putShort(8)
            .put("data".toByteArray()).putInt(8000 * seconds)
        file.outputStream().buffered().use { out ->
            out.write(header.array())
            val silence = ByteArray(8000) { 128.toByte() }
            repeat(seconds) { out.write(silence) }
        }
        return file
    }
    @Before fun setup() {
        dir.mkdirs()
        val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlayerService::class.java))).buildAsync()
        controller = future.get(12, TimeUnit.SECONDS)
    }
    @After fun cleanup() {
        main { controller.stop(); controller.clearMediaItems(); controller.release() }
        runBlocking { db.remove(id) }
        File(dir, "silence.wav").delete()
        downloaded.delete()
        dir.delete()
    }
    private fun start(file: File) {
        val template = parseFeed(id, inst.context.assets.open("podcast.xml").use { it.readBytes() }).episodes.single()
        val ep = template.copy(localFile = file.path, state = "已下載")
        runBlocking { db.put(ep) }
        main {
            val media = MediaItem.Builder().setMediaId(ep.key).setUri(Uri.fromFile(file)).build()
            controller.volume = 0.01f
            controller.setMediaItem(media)
            controller.prepare()
            controller.play()
        }
    }
    private fun waitFor(check: (MediaController) -> Boolean) {
        repeat(100) {
            var ready = false
            main { ready = check(controller) }
            if (ready) return
            Thread.sleep(100)
        }
        error("Playback timeout")
    }

    @Test fun standbyPlayback() {
        val optIn = InstrumentationRegistry.getArguments().getString("standby") == "true"
        Assume.assumeTrue(optIn)
        val podcast = StandbyCard.Podcast("下一本讀什麼", "如何在忙碌的生活中，找回每天閱讀的時間？")
        val radio = StandbyCard.Radio("中廣音樂網")
        val reading = StandbyCard.Reading("沒有封面的書", "測試作者", null)
        fun save(name: String, image: android.graphics.Bitmap) {
            File(app.cacheDir, "standby-$name.png").outputStream().use {
                assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        fun verify(name: String, card: StandbyCard) {
            val expected = StandbyArt.render(card)
            repeat(30) {
                inst.waitForIdleSync()
                val screen = inst.uiAutomation.takeScreenshot()
                val error = (10..790 step 12).sumOf { y -> (10..470 step 12).sumOf { x ->
                    kotlin.math.abs(android.graphics.Color.red(expected.getPixel(x, y)) -
                        android.graphics.Color.red(screen.getPixel(x, y)))
                }}
                if (error < 3000) {
                    save(name, screen)
                    return
                }
                Thread.sleep(150)
            }
            fail("Panel mismatch: $name")
        }
        val fallback = StandbyArt.render(reading)
        save("text", fallback)
        val long = StandbyArt.render(StandbyCard.Podcast("長頻道".repeat(40), "很長的單集名稱".repeat(60)))
        assertEquals(800, long.height)
        val uri = app.saveStandby(fallback)
        try {
            app.contentResolver.openInputStream(uri)!!.use {
                val jpg = android.graphics.BitmapFactory.decodeStream(it)!!
                assertEquals(480, jpg.width)
                assertEquals(800, jpg.height)
            }
        } finally { app.contentResolver.delete(uri, null, null) }
        val file = Uri.fromFile(wav(60))
        androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { scene ->
            fun startItem(key: String, title: String, artist: String?) {
                main {
                    controller.volume = 0f
                    controller.setMediaItem(MediaItem.Builder().setUri(file).setMediaId(key).setMediaMetadata(
                        MediaMetadata.Builder().setTitle(title).setArtist(artist).build()).build())
                    controller.prepare()
                    controller.play()
                }
                waitFor { it.isPlaying && it.currentMediaItem?.mediaId == key }
            }
            startItem("$id/item", podcast.title, podcast.channel)
            scene.onActivity { it.connectPlayer() }
            waitFor {
                var connected = false
                scene.onActivity { a -> connected = a.standby.card() == podcast }
                connected
            }
            scene.onActivity { it.standby.show() }
            verify("podcast", podcast)
            startItem("radio:standby", radio.name, null)
            verify("radio", radio)
            main { controller.pause() }
            waitFor { !it.isPlaying }
            Thread.sleep(500)
            scene.onActivity {
                assertTrue(it.standby.visible)
                assertTrue(it.standby.card() is StandbyCard.Reading)
                it.standby.stop()
            }
            main { controller.volume = 1f }
        }
    }

    @Test fun radioRecoversFromIoFailure() {
        val file = File(dir, "silence.wav")
        file.delete()
        val item = MediaItem.Builder().setMediaId("radio:io").setUri(Uri.fromFile(file)).build()
        main {
            controller.volume = 0f
            controller.setMediaItem(item)
            controller.prepare()
            controller.play()
        }
        waitFor { app.radioRetry.value && it.playerError != null }
        wav(3)
        waitFor { it.isPlaying && it.currentPosition > 150 && !app.radioRetry.value }
        main { controller.stopRadio() }
    }

    @Test fun radioReconnectAndCancel() {
        val item = MediaItem.Builder().setMediaId("radio:synthetic").setUri(Uri.fromFile(wav(1))).build()
        main {
            controller.volume = 0f
            controller.setMediaItem(item)
            controller.prepare()
            controller.play()
        }
        waitFor { it.isPlaying }
        waitFor { app.radioRetry.value }
        waitFor { it.isPlaying && !app.radioRetry.value }
        waitFor { app.radioRetry.value }
        main { controller.stopRadio() }
        waitFor { it.currentMediaItem == null && !app.radioRetry.value }
        Thread.sleep(5300)
        main { assertNull(controller.currentMediaItem) }
    }

    @Test fun liveRadio() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("radio") == "true")
        val failures = mutableListOf<String>()
        main { controller.volume = 0f }
        for (station in presetStations) {
            val start = SystemClock.elapsedRealtime()
            main { controller.startStation(station) }
            var played = false
            var error = ""
            while (!played && SystemClock.elapsedRealtime() - start < 20000) {
                Thread.sleep(200)
                main {
                    if (controller.currentMediaItem?.mediaId == station.mediaId) {
                        played = controller.isPlaying && controller.currentPosition > 500
                        controller.playerError?.let { error = it.errorCodeName }
                    }
                }
            }
            Log.i("RadioTest", "${station.id} played=$played ms=${SystemClock.elapsedRealtime() - start} $error")
            if (!played) failures.add(station.name + " " + error)
        }
        assertTrue("Failed: $failures", failures.isEmpty())
        val power = app.getSystemService(PowerManager::class.java)
        var pos = 0L
        main { pos = controller.currentPosition }
        try {
            inst.uiAutomation.executeShellCommand("input keyevent 223").close()
            Thread.sleep(37000)
            assertFalse(power.isInteractive)
            main {
                assertTrue(controller.isPlaying)
                assertTrue(controller.currentPosition >= pos + 32000)
                app.timer.value = SystemClock.elapsedRealtime() + 1200
            }
            waitFor { it.currentMediaItem == null && !it.isPlaying && app.timer.value == 0L }
        } finally {
            inst.uiAutomation.executeShellCommand("input keyevent 224").close()
        }
    }

    @Test fun localPlayback() {
        val file = downloaded.apply { parentFile!!.mkdirs() }
        inst.context.assets.open("tone.wav").use { storeAudio(it, file, 8044) }
        start(file)
        waitFor { it.isPlaying }
        waitFor { it.playbackState == Player.STATE_ENDED && it.duration == 1000L }
        runBlocking {
            withTimeout(5000) {
                db.episodes().first { items -> items.any {
                    it.feedId == id && it.localFile == null && it.positionMs == 0L && it.state == "已播完"
                } }
            }
        }
        assertFalse(file.exists())
        val paused = wav(80).copyTo(downloaded)
        start(paused)
        waitFor { it.isPlaying && it.duration == 80000L }
        main {
            controller.seekTo(20000)
            controller.setPlaybackSpeed(1.5f)
            app.timer.value = SystemClock.elapsedRealtime() + 1800
        }
        waitFor { !it.isPlaying && it.currentPosition in 21000L..28000L }
        runBlocking {
            withTimeout(5000) { db.episodes().first { list -> list.any { it.feedId == id && it.positionMs > 21000 } } }
            val saved = db.episode(id,"ep18")!!
            assertEquals(paused.path, saved.localFile)
            assertTrue(paused.isFile)
            app.downloads.removeAudio(saved, ended = false)
            assertFalse(paused.exists())
            val removed = db.episode(id,"ep18")!!
            assertNull(removed.localFile)
            assertEquals(saved.positionMs, removed.positionMs)
        }
    }

    @Test fun screenOff45() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("soak") == "true")
        start(wav(46 * 60))
        waitFor { it.isPlaying }
        val begin = SystemClock.elapsedRealtime()
        val power = app.getSystemService(PowerManager::class.java)
        repeat(46) { minute ->
            while (SystemClock.elapsedRealtime() - begin < minute * 60000L) Thread.sleep(500)
            var pos = 0L
            var playing = false
            main { pos = controller.currentPosition; playing = controller.isPlaying }
            Log.i("PocketSoak", "minute=$minute position=$pos playing=$playing screen=${power.isInteractive}")
            assertTrue(playing && pos >= minute * 60000L - 5000)
        }
    }
}
