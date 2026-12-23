package tw.inkpocket.s4

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

const val UNKNOWN_AUTHOR = "作者不詳"
data class AuthorGroup(val name: String, val total: Int)
data class BookLabel(val category: String, val title: String, val author: String)

// Parse only the basename. The final hyphen separates the author, so a title
// such as "A-B" stays intact. Unnamed documents keep their original metadata.
fun fileLabel(path: String): BookLabel? {
    val name = path.substringAfterLast('/').substringAfterLast('\\').removePrefix("primary:").trim()
    if (!name.endsWith(".epub", true) && !name.endsWith(".txt", true)) return null
    val stem = name.substringBeforeLast('.')
    if (!stem.startsWith('[')) return null
    val close = stem.indexOf(']')
    if (close <= 1) return null
    val rest = stem.substring(close + 1).trimStart()
    val split = rest.lastIndexOf('-')
    if (!rest.startsWith('-') || split <= 1) return null
    val category = stem.substring(1, close).trim()
    val title = rest.substring(1, split).trim()
    val author = rest.substring(split + 1).trim()
    if (category.isEmpty() || title.isEmpty() || author.isEmpty()) return null
    return BookLabel(category, title, author)
}

fun labelFor(file: String, title: String, author: String): BookLabel =
    fileLabel(file) ?: BookLabel("", title, author.trim().ifEmpty { UNKNOWN_AUTHOR })

fun Book.withFileName(name: String): Book {
    val label = fileLabel(name) ?: return this
    return copy(shelfAuthor = label.author, shelfTitle = label.title, category = label.category)
}

fun Book.indexed(): Book {
    // A SAF provider may supply an opaque document ID. In that case we have
    // already captured the display name from the cursor before EPUB parsing.
    if (category.isNotBlank() && shelfAuthor.isNotBlank() && shelfTitle.isNotBlank()) return this
    val label = labelFor(documentId, title, author)
    return copy(shelfAuthor = label.author, shelfTitle = label.title, category = label.category)
}

// No book files are read and no cover or progress fields are rewritten.
val authorUpgrade = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Book ADD COLUMN shelfAuthor TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE Book ADD COLUMN shelfTitle TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE Book ADD COLUMN category TEXT NOT NULL DEFAULT ''")
        db.compileStatement("UPDATE Book SET shelfAuthor=?, shelfTitle=?, category=? WHERE rowid=?").use { update ->
            var last = Long.MIN_VALUE
            while (true) {
                val batch = ArrayList<Pair<Long, BookLabel>>(256)
                db.query("SELECT rowid, documentId, title, author FROM Book WHERE rowid > ? ORDER BY rowid LIMIT 256",
                    arrayOf<Any>(last)).use { cursor ->
                    while (cursor.moveToNext()) {
                        last = cursor.getLong(0)
                        batch.add(last to labelFor(cursor.getString(1), cursor.getString(2), cursor.getString(3)))
                    }
                }
                for ((id, label) in batch) {
                    update.bindString(1, label.author)
                    update.bindString(2, label.title)
                    update.bindString(3, label.category)
                    update.bindLong(4, id)
                    update.executeUpdateDelete()
                }
                if (batch.size < 256) break
            }
        }
        db.execSQL("CREATE INDEX index_Book_shelfAuthor_shelfTitle ON Book(shelfAuthor, shelfTitle)")
    }
}
