package tw.inkpocket.s4

import android.content.*
import android.graphics.*
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.system.Os
import android.util.LruCache
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.IOException
import java.util.UUID

private fun String.mime() = when (substringAfterLast('.').lowercase()) {
    "epub" -> EPUB
    "txt" -> "text/plain"
    else -> null
}

// This S4 lacks a document picker. For this shared folder, the reader opens
// a MediaStore item with its own access. The launcher never grants file access.
const val SHARED_BOOKS = "/storage/emulated/0/Books/book"
private val mediaItem = Regex("content://media/external/file/[1-9][0-9]*")
fun Book.isSharedEpub() = sourceId == SHARED_BOOKS && mime == EPUB && mediaItem.matches(uri)

internal fun ContentResolver.epubSource(book: Book): Uri? {
    if (!book.isSharedEpub()) return book.uri.toUri()
    val id = "primary:Books/book/" + book.documentId
    val tree = persistedUriPermissions.firstOrNull {
        it.isReadPermission && it.uri.authority == PICKER_AUTHORITY &&
            DocumentsContract.isTreeUri(it.uri) && id.startsWith(DocumentsContract.getTreeDocumentId(it.uri) + "/")
    }?.uri ?: return null
    return DocumentsContract.buildDocumentUriUsingTree(tree, id)
}

class BookIndex(private val app: Pocket, private val shelf: Shelf = app.shelf) {
    val inbox by lazy { app.getExternalFilesDir("Books") ?: File(app.filesDir, "Books") }
    private val covers by lazy { File(app.filesDir, "covers").apply { mkdirs() } }
    private val cache = LruCache<String, Bitmap>(12)
    private val resolver = app.contentResolver
    internal val fonts by lazy { EpubCache(File(app.cacheDir, "epub-font")) }

    internal suspend fun readerFont(book: Book): Book {
        if (book.mime != EPUB) return book
        val source = requireNotNull(resolver.epubSource(book))
        val context = currentCoroutineContext()
        // Check access even on hits. Stat the opened file, not the older shelf entry.
        val descriptor = requireNotNull(resolver.openFileDescriptor(source, "r"))
        val file = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            val stat = Os.fstat(descriptor.fileDescriptor)
            val modified = if (android.os.Build.VERSION.SDK_INT >= 27)
                stat.st_mtime * 1_000_000_000L + stat.st_mtim.tv_nsec else stat.st_mtime
            fonts.prepare(source.toString(), stat.st_size, modified, { context.ensureActive() }) { input }
        } ?: return book
        val uri = FileProvider.getUriForFile(app, app.packageName + ".books", file)
        return book.copy(uri = uri.toString())
    }
    val scanning = MutableStateFlow(false)
    private var task: Job? = null
    fun cancel() = task?.cancel()

    fun scan(uri: Uri? = null, tree: Boolean = false, rebuild: Boolean = false, shared: Boolean = false) {
        if (!scanning.compareAndSet(false, true)) return
        task = app.scope.launch {
            try {
                val result = when {
                    uri == null -> local(inbox.apply { mkdirs() }, rebuild)
                    shared -> copyShared(uri)
                    else -> {
                        require(uri.scheme == "content")
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        documents(uri, tree, rebuild)
                    }
                }
                app.message.emit("找到 ${result.first} 本，更新 ${result.second} 本")
            } catch (e: CancellationException) {
                app.message.tryEmit("已取消，保留已匯入的書")
                throw e
            } catch (_: Exception) {
                app.message.emit("無法匯入，請重新授權或檢查 EPUB／TXT 檔案")
            } finally { scanning.value = false }
        }
    }

    private suspend fun copyShared(uri: Uri): Pair<Int, Int> {
        require(uri.scheme == "content" && uri.authority != app.packageName + ".books")
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            check(it.moveToFirst())
            File(it.getString(0)).name
        } ?: error("檔名")
        require(name.mime() != null)
        val dir = File(app.filesDir, "Books").apply { mkdirs() }
        val dest = File(dir, "${UUID.randomUUID()}.$name")
        try {
            resolver.openInputStream(uri)!!.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(32768)
                    var size = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        size += n
                        require(size <= 128 * 1024 * 1024 && dir.usableSpace > 8388608)
                        out.write(buf, 0, n)
                    }
                }
            }
            return 1 to ingest(listOf(localBook(dest, name)), true)
        } catch (e: Exception) { dest.delete(); throw e }
    }

    private fun localBook(file: File, name: String) = Book(file.parent!!, file.name,
        FileProvider.getUriForFile(app, app.packageName + ".books", file).toString(),
        name.substringBeforeLast('.'), "", name.mime()!!, file.length(), file.lastModified()).withFileName(name)

    private suspend fun local(dir: File, rebuild: Boolean): Pair<Int, Int> {
        var updated = 0
        var count = 0
        dir.walkTopDown().maxDepth(12).filter { it.isFile && it.name.mime() != null }
            .chunked(64).forEach { files ->
                currentCoroutineContext().ensureActive()
                files.groupBy { it.parent }.values.forEach { batch ->
                    count += batch.size
                    updated += ingest(batch.map { localBook(it, it.name) }, rebuild)
                }
            }
        return count to updated
    }

    private suspend fun documents(root: Uri, tree: Boolean, rebuild: Boolean): Pair<Int, Int> {
        val fields = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        val pending = ArrayDeque<Uri>()
        val visited = hashSetOf<String>()
        fun children(id: String) {
            if (visited.add(id)) pending.add(DocumentsContract.buildChildDocumentsUriUsingTree(root, id))
        }
        if (tree) children(DocumentsContract.getTreeDocumentId(root)) else pending.add(root)
        val batch = mutableListOf<Book>()
        var count = 0
        var updated = 0
        while (pending.isNotEmpty()) {
            val query = pending.removeFirst()
            val cursor = resolver.query(query, fields, null, null, null) ?: throw IOException()
            cursor.use {
                while (it.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val id = it.getString(0)
                    val name = it.getString(1) ?: continue
                    if (tree && it.getString(2) == Document.MIME_TYPE_DIR) {
                        children(id)
                        continue
                    }
                    val mime = name.mime() ?: continue
                    val uri = if (tree) DocumentsContract.buildDocumentUriUsingTree(root, id) else root
                    val key = documentKey(root.authority, root.toString(), id)
                    batch.add(Book(key.first, key.second, uri.toString(), name.substringBeforeLast('.'),
                        "", mime, it.getLong(3), it.getLong(4)).withFileName(name))
                    count++
                    if (batch.size == 64) {
                        updated += ingest(batch, rebuild)
                        batch.clear()
                    }
                }
            }
        }
        return count to updated + ingest(batch, rebuild)
    }

    suspend fun ingest(batch: List<Book>, rebuild: Boolean): Int {
        if (batch.isEmpty()) return 0
        // A single selected parent can span several existing source IDs.
        if (batch.any { it.sourceId != batch.first().sourceId }) {
            return batch.groupBy { it.sourceId }.values.sumOf { ingest(it, rebuild) }
        }
        val old = shelf.known(batch.first().sourceId, batch.map { it.documentId }).associateBy { it.documentId }
        val changed = batch.filter { b ->
            val prior = old[b.documentId]
            rebuild || prior == null || !prior.sameFileAs(b)
        }.map { b ->
            currentCoroutineContext().ensureActive()
            if (b.mime != EPUB) b else {
                val meta = runCatching { epub { resolver.openInputStream(Uri.parse(b.uri))!! } }.getOrNull()
                val cover = meta?.image?.let { runCatching { thumbnail(it) }.getOrNull() }
                b.copy(title = meta?.title?.ifBlank { b.title } ?: b.title, author = meta?.author.orEmpty(), coverKey = cover)
            }
        }
        shelf.merge(changed)
        changed.forEach { b -> old[b.documentId]?.coverKey?.let { File(covers, it).delete() } }
        return changed.size
    }

    private fun thumbnail(bytes: ByteArray): String {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        require(opts.outWidth in 1..8192 && opts.outHeight in 1..8192)
        while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > 384)
            opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
        opts.inJustDecodeBounds = false
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)!!
        val gray = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.RGB_565)
        Canvas(gray).drawBitmap(src, 0f, 0f, Paint().apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        })
        val key = UUID.randomUUID().toString()
        File(covers, key).outputStream().use { check(gray.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
        return key
    }

    // The stock S4 reader misidentifies Big5. Pass a stable UTF-8 copy only
    // after a strict decode, keeping the source URI and bytes intact.
    @Synchronized
    fun readable(book: Book): Book {
        if (book.isSharedEpub()) return book
        val uri = Uri.parse(book.uri)
        fun stream() = resolver.openInputStream(uri) ?: throw IOException()
        stream().use { input ->
            if (input.read() < 0) throw IOException()
        }
        if (book.mime == EPUB) return book
        val sample = stream().use { input ->
            val bytes = ByteArray(65536)
            var end = 0
            while (end < bytes.size) {
                val read = input.read(bytes, end, bytes.size - end)
                if (read <= 0) break
                end += read
            }
            bytes.copyOf(end)
        }
        val decoder = Charsets.UTF_8.newDecoder()
        val result = decoder.decode(java.nio.ByteBuffer.wrap(sample), java.nio.CharBuffer.allocate(sample.size),
            sample.size < 65536)
        if (!result.isError) return book
        val folder = File(app.cacheDir, "utf8").apply { mkdirs() }
        val signature = "${book.uri}|${book.modified}|${book.size}"
        val filename = UUID.nameUUIDFromBytes(signature.toByteArray()).toString().take(12)
        val target = File(folder, "UTF8-$filename.txt")
        val part = File(folder, "$filename.part")
        try {
            val big5 = java.nio.charset.Charset.forName("Big5").newDecoder()
            java.io.InputStreamReader(stream(), big5).use { reader ->
                part.bufferedWriter().use { out ->
                    val buffer = CharArray(8192)
                    var total = 0L
                    while (true) {
                        val n = reader.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > 64L * 1024 * 1024 || folder.usableSpace < 8388608) throw IOException()
                        out.write(buffer, 0, n)
                    }
                }
            }
            if (!part.renameTo(target)) throw IOException()
            val converted = FileProvider.getUriForFile(app, app.packageName + ".books", target)
            return book.copy(uri = converted.toString())
        } catch (_: java.nio.charset.CharacterCodingException) {
            return book
        } finally { part.delete() }
    }

    suspend fun cover(key: String): Bitmap? = cache.get(key) ?: withContext(Dispatchers.IO) {
        BitmapFactory.decodeFile(File(covers, key).path)?.also { cache.put(key, it) }
    }
}

interface ReaderGateway {
    fun choices(book: Book): List<Pair<String, ComponentName>>
    fun open(book: Book, component: ComponentName)
}

class AndroidReader(private val context: Context) : ReaderGateway {
    private fun view(b: Book) = Intent(Intent.ACTION_VIEW).apply {
        val uri = Uri.parse(b.uri)
        setDataAndType(uri, b.mime)
        if (!b.isSharedEpub()) {
            clipData = ClipData.newRawUri("book", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    override fun choices(book: Book) = context.packageManager.queryIntentActivities(view(book), 0).map {
        it.loadLabel(context.packageManager).toString() to ComponentName(it.activityInfo.packageName, it.activityInfo.name)
    }
    override fun open(book: Book, component: ComponentName) {
        context.startActivity(view(book).setComponent(component))
    }
}
