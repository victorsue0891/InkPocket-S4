package tw.inkpocket.s4

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assume.assumeTrue
import org.junit.Test

/** USB import for a user-selected set of MediaStore entries. No network or storage grant. */
class SharedShelfImport {
    @Test fun installCatalog() {
        val args = InstrumentationRegistry.getArguments()
        val expected = args.getString("sharedCatalogSha256").orEmpty()
        assumeTrue(expected.matches(Regex("[a-f0-9]{64}")))
        val expectedCount = args.getString("sharedCount")!!.toInt()
        check(expectedCount in 1..50000)
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Pocket
        val db = app.shelf
        val archive = File(app.cacheDir, "s4-shelf-$expected.zip")
        check(archive.length() in 1..536870912L)
        val digest = MessageDigest.getInstance("SHA-256")
        archive.inputStream().buffered().use { input ->
            val block = ByteArray(65536)
            while (true) {
                val n = input.read(block)
                if (n < 0) break
                digest.update(block, 0, n)
            }
        }
        check(digest.digest().joinToString("") { "%02x".format(it) } == expected)
        val covers = File(app.filesDir, "covers").apply { mkdirs() }
        val seen = hashSetOf<String>()
        val ids = hashSetOf<Long>()
        ZipFile(archive).use { zip ->
            val manifest = zip.getEntry("books.jsonl")!!
            check(manifest.size in 1..67108864L)
            val batch = ArrayList<Book>(96)
            fun commit() {
                if (batch.isEmpty()) return
                runBlocking { db.merge(batch) }
                batch.clear()
            }
            zip.getInputStream(manifest).bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val row = JSONArray(line)
                    val path = row.getString(0)
                    val id = row.getLong(1)
                    check(path.endsWith(".epub", true) && path.split('/').none { it == ".." || it == "." || it.isEmpty() })
                    check(seen.add(path) && ids.add(id) && id > 0 && ids.size <= expectedCount)
                    val key = row.getString(6).takeIf { it.isNotBlank() }
                    if (key != null) {
                        check(key == "s4-$id.jpg")
                        val entry = zip.getEntry(key)!!
                        check(entry.size in 1..524288L)
                        val thumb = File(covers, key)
                        val tmp = File(covers, "$key.part")
                        try {
                            zip.getInputStream(entry).use { input ->
                                tmp.outputStream().use { out -> check(input.copyTo(out) == entry.size) }
                            }
                            check(tmp.renameTo(thumb))
                        } finally { tmp.delete() }
                    }
                    val book = Book(SHARED_BOOKS, path, "content://media/external/file/$id",
                        row.getString(4), row.getString(5), EPUB, row.getLong(2), row.getLong(3), key)
                    check(book.title.isNotBlank() && book.size > 0 && book.isSharedEpub())
                    batch.add(book)
                    if (batch.size == 96) commit()
                }
            }
            check(seen.size == expectedCount)
            commit()
        }
        check(archive.delete())
    }
}
