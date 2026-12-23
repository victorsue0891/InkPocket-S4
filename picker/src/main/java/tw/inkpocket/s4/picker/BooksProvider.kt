package tw.inkpocket.s4.picker

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Environment
import android.system.Os
import android.system.OsConstants
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

/** Grants are read-only and Android checks tree containment on every URI. */
class BooksProvider : DocumentsProvider() {
    private val paths by lazy { BookPaths(Environment.getExternalStorageDirectory()) }
    private val docColumns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val columns = projection ?: arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
            Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES)
        return MatrixCursor(columns).apply {
            addRow(columns.map { column ->
                when (column) {
                    Root.COLUMN_ROOT_ID -> "books"
                    Root.COLUMN_DOCUMENT_ID -> PRIMARY
                    Root.COLUMN_TITLE -> "墨間書籍"
                    Root.COLUMN_FLAGS -> Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_IS_CHILD
                    Root.COLUMN_MIME_TYPES -> "$EPUB\n$TEXT"
                    else -> null
                }
            })
        }
    }

    private fun MatrixCursor.addFile(file: File) {
        // Only one stat per entry when a folder contains thousands of files.
        val info = try { Os.lstat(file.path) } catch (_: android.system.ErrnoException) { return }
        val directory = OsConstants.S_ISDIR(info.st_mode)
        if (!directory && (!OsConstants.S_ISREG(info.st_mode) || file.bookMime() == null)) return
        val columns = columnNames
        val row = newRow()
        for (c in columns) {
            row.add(when (c) {
                Document.COLUMN_DOCUMENT_ID -> paths.id(file)
                Document.COLUMN_DISPLAY_NAME -> if (file == paths.root) "內部儲存空間" else file.name
                Document.COLUMN_MIME_TYPE -> if (directory) Document.MIME_TYPE_DIR else file.bookMime()
                Document.COLUMN_LAST_MODIFIED -> info.st_mtime * 1000L
                Document.COLUMN_SIZE -> if (directory) null else info.st_size
                Document.COLUMN_FLAGS -> if (android.os.Build.VERSION.SDK_INT >= 30 && directory && !selectable(paths.id(file).removePrefix(PRIMARY)))
                    Document.FLAG_DIR_BLOCKS_OPEN_DOCUMENT_TREE else 0
                else -> null
            })
        }
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: docColumns).apply { addFile(paths.resolve(documentId)) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?,
                                     sortOrder: String?): Cursor {
        val dir = paths.resolve(parentDocumentId)
        val children = dir.listFiles() ?: throw FileNotFoundException()
        return MatrixCursor(projection ?: docColumns, children.size).apply {
            for (child in children) if (allowedPath(paths.id(child).removePrefix(PRIMARY))) addFile(child)
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        parentDocumentId.startsWith(PRIMARY) && documentId.startsWith(PRIMARY) &&
            descendant(parentDocumentId.removePrefix(PRIMARY), documentId.removePrefix(PRIMARY))

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        signal?.throwIfCanceled()
        val file = paths.resolve(documentId)
        if (!file.isFile) throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
