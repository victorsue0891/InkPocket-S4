package tw.inkpocket.s4

import android.net.Uri
import android.provider.Settings
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Run each phase explicitly, with one user-approved device reboot in between. */
class RebootTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Pocket
    private val id = "instrumentation-reboot"
    private val folder = File(app.filesDir, id)
    private val clip = File(folder, "resume.wav")
    private val marker = File(folder, "boot")
    private fun bootCount() = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT)
    private fun phase(name: String) = assumeTrue(InstrumentationRegistry.getArguments().getString("phase") == name)

    @Test fun beforeReboot() {
        phase("before")
        folder.mkdirs()
        val bytes = 8000 * 90
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(8000).putShort(1).putShort(8)
            .put("data".toByteArray()).putInt(bytes)
        val wav = header.array() + ByteArray(bytes) { 128.toByte() }
        storeAudio(wav.inputStream(), clip, wav.size.toLong())
        val item = Episode(id, "resume", "離線續聽測試", "https://example.invalid/test", 90000, 0, clip.path, "已下載")
        runBlocking {
            app.shelf.put(item)
            app.shelf.save(id, "resume", 23000, 90000, System.currentTimeMillis())
        }
        marker.writeText(bootCount().toString())
    }

    @Test fun afterReboot() {
        phase("after")
        assertTrue(bootCount() > marker.readText().toInt())
        val episode = runBlocking { app.shelf.episode(id, "resume")!! }
        assertEquals(23000L, episode.positionMs)
        assertTrue(File(episode.localFile!!).isFile)
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            scene.onActivity { it.connectPlayer() }
            var ready = false
            for (i in 0..100) {
                scene.onActivity { ready = it.controller != null }
                if (ready) break
                Thread.sleep(100)
            }
            assertTrue(ready)
            scene.onActivity {
                assertFalse(it.controller!!.isPlaying)
                it.play(episode)
            }
            var resumed = false
            for (i in 0..100) {
                scene.onActivity {
                    val player = it.controller!!
                    resumed = player.isPlaying && player.currentPosition in 23001L..30000L
                    if (resumed) {
                        player.pause()
                        player.clearMediaItems()
                    }
                }
                if (resumed) break
                Thread.sleep(100)
            }
            assertTrue("not resumed at saved offset", resumed)
        }
        runBlocking { app.shelf.remove(id) }
        marker.delete()
        clip.delete()
        folder.delete()
    }
}
