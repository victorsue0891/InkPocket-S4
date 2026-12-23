package tw.inkpocket.s4

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class RecoveryTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Pocket
    private fun fixture(name: String) = inst.context.assets.open(name).use { it.readBytes() }

    @Test fun downloadsAndRestart() = runBlocking {
        val name = "test-queue.db"
        app.deleteDatabase(name)
        fun create() = Room.databaseBuilder(app, Library::class.java, name).build()
        val db = create()
        val shelf = db.shelf()
        val tone = fixture("tone.wav")
        val calls = AtomicInteger()
        val local = secureClient.newBuilder().addInterceptor { chain ->
            if (calls.incrementAndGet() == 1) throw IOException("simulated loss")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(tone.toResponseBody()).build()
        }.build()
        val first = parseFeed("fixture", fixture("podcast.xml")).episodes.single()
        val second = first.copy(stableId = "ep19")
        shelf.put(first)
        shelf.put(second)
        val dir = File(app.cacheDir, "queue-test").apply { mkdirs() }
        val partial = File(dir, "abandoned.part").apply { writeText("incomplete") }
        val queue = Downloads(app, local, dir, shelf)
        val job = queue.start()
        suspend fun until(id: String, status: String) = withTimeout(15000) {
            shelf.episodes().first { list -> list.any { it.stableId == id && it.state == status } }
        }
        try {
            queue.enqueue(first)
            until(first.stableId, "下載失敗")
            assertFalse(partial.exists())
            assertNull(shelf.episode(first.feedId, first.stableId)!!.localFile)
            queue.enqueue(first)
            queue.enqueue(second)
            until(second.stableId, "已下載")
            until(first.stableId, "已下載")
            assertEquals(3, calls.get())
            shelf.save(first.feedId, first.stableId, 350, 1000, 1)
        } finally {
            job.cancelAndJoin()
            db.close()
        }
        val restart = create()
        val episodes = restart.shelf().episodes().first()
        assertEquals(2, episodes.size)
        assertEquals(350L, episodes.first().positionMs)
        episodes.forEach { ep ->
            val file = File(ep.localFile!!)
            assertArrayEquals(tone, file.readBytes())
            file.delete()
        }
        restart.close()
        app.deleteDatabase(name)
        dir.delete()
        Unit
    }

    @Test fun bookIndexAndMissingDocument() = runBlocking {
        val room = Room.inMemoryDatabaseBuilder(app, Library::class.java).build()
        val shelf = room.shelf()
        val index = BookIndex(app, shelf)
        val sample = Book("books", "file", "content://tw.inkpocket.s4.books/books/absent.test",
            "長標題".repeat(30), "", EPUB, 1234, 100)
        val list = listOf(sample, sample.copy(documentId = "other"))
        assertEquals(2, index.ingest(list, false))
        shelf.pin("books","file")
        shelf.opened("books","file",34)
        assertEquals(0, index.ingest(list, false))
        assertEquals(2, index.ingest(list, true))
        val current = shelf.latest().first()!!
        assertTrue(current.pinned)
        assertEquals(34L, current.lastOpenedAt)
        assertEquals(sample.title, current.title)
        assertEquals(2, shelf.page("長標",0,0,5).first().size)
        assertEquals(1, shelf.page("",1,0,5).first().size)
        assertTrue(runCatching { index.readable(current) }.isFailure)
        room.close()
    }
}
