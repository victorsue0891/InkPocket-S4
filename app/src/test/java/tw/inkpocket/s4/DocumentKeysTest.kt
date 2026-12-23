package tw.inkpocket.s4

import org.junit.Assert.*
import org.junit.Test

class DocumentKeysTest {
    @Test fun originalCatalogAndNestedSelectionsShareOneKey() {
        val id = "primary:Books/book/作者/某書.epub"
        for (authority in listOf(PICKER_AUTHORITY, "com.android.externalstorage.documents")) {
            val key = documentKey(authority, "nested", id)
            assertEquals(SHARED_BOOKS to "作者/某書.epub", key)
            assertEquals(key, documentKey(authority, "parent", id))
        }
        assertEquals("unrelated" to id, documentKey("other", "unrelated", id))
        val unsafe = "primary:Books/book/../other"
        assertEquals("tree" to unsafe, documentKey(PICKER_AUTHORITY, "tree", unsafe))
        assertNotEquals(SHARED_BOOKS, documentKey(PICKER_AUTHORITY, "tree", "primary:Books/book2/a").first)
    }

    @Test fun keepExistingMediaRecordsUntilTheFileChanges() {
        val original = Book(SHARED_BOOKS, "a.epub", "content://media/external/file/15", "a", "", EPUB, 999, 123000)
        val incoming = original.copy(uri = "content://$PICKER_AUTHORITY/tree/...", modified = 123980)
        assertTrue(original.sameFileAs(incoming))
        assertFalse(original.sameFileAs(incoming.copy(modified = 124000)))
        assertFalse(original.sameFileAs(incoming.copy(size = 800)))
        assertFalse(original.sameFileAs(incoming.copy(documentId = "other.epub")))
    }
}
