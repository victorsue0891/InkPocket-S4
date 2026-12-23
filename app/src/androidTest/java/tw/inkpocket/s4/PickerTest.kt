package tw.inkpocket.s4

import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class PickerTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Pocket
    private val resolver = app.contentResolver

    @Test fun persistedReadOnlyTree() {
        val expected = InstrumentationRegistry.getArguments().getString("bookCount")?.toIntOrNull()
        assumeTrue(expected != null)
        val grant = resolver.persistedUriPermissions.single {
            it.uri.authority == PICKER_AUTHORITY && DocumentsContract.isTreeUri(it.uri) &&
                DocumentsContract.getTreeDocumentId(it.uri) == "primary:Books/book"
        }
        assertTrue(grant.isReadPermission)
        assertFalse(grant.isWritePermission)
        val root = grant.uri
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(root, DocumentsContract.getTreeDocumentId(root))
        val id = resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
            null, null, null)!!.use { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor.getString(0) else null }
                .first { it.endsWith(".epub", true) }
        }
        val first = DocumentsContract.buildDocumentUriUsingTree(root, id)
        assertTrue(resolver.openInputStream(first)!!.use { it.read() >= 0 })
        val sibling = DocumentsContract.buildDocumentUriUsingTree(root, "primary:Books/book2/test.txt")
        val permitted = try {
            DocumentsContract.isChildDocument(resolver,
                DocumentsContract.buildDocumentUriUsingTree(root, "primary:Books/book"), sibling)
        } catch (_: SecurityException) { false } // The framework enforces the tree before querying.
        assertFalse(permitted)
        runBlocking {
            val result = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(120000) { app.message.first { it.startsWith("找到") || it.startsWith("無法匯入") } }
            }
            app.books.scan(root, tree = true)
            assertEquals("找到 $expected 本，更新 0 本", result.await())
        }
    }

    @Test fun importedFixture() {
        val folder = InstrumentationRegistry.getArguments().getString("fixture")
        assumeTrue(folder == "Books/00-InkPocket-Test-17")
        val source = "content://$PICKER_AUTHORITY"
        val prefix = "primary:$folder/"
        val grants = resolver.persistedUriPermissions.filter {
            it.uri.authority == PICKER_AUTHORITY && it.uri.lastPathSegment?.startsWith("primary:$folder") == true
        }
        assertEquals(2, grants.size)
        assertTrue(grants.all { it.isReadPermission && !it.isWritePermission })
        runBlocking {
            val ids = listOf(prefix + "test.epub", prefix + "Nested/test.txt")
            val samples = app.shelf.known(source, ids)
            assertEquals(2, samples.size)
            for (book in samples) {
                assertTrue(book.title.isNotBlank())
                assertTrue(book.size > 0)
                assertEquals(book, app.books.readable(book))
                assertTrue(AndroidReader(app).choices(book).isNotEmpty())
            }
            for (book in samples) {
                app.shelf.forget(book)
                book.coverKey?.takeIf { it.matches(Regex("[a-f0-9-]{36}")) }?.let {
                    File(app.filesDir, "covers/$it").delete()
                }
            }
        }
        grants.forEach { resolver.releasePersistableUriPermission(it.uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }
}
