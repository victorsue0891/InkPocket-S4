package tw.inkpocket.s4

import java.io.*
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val MIB = 1024 * 1024
private const val MAX_BOOK = 32L * MIB
private const val MAX_ENTRIES = 4096
private const val MAX_TEXT = 2 * MIB

/** Private cache. A null result means the original already uses the reader's font. */
internal class EpubCache(private val dir: File, private val capacity: Long = 64L * MIB) {
    @Synchronized fun clear() {
        dir.listFiles()?.forEach { check(it.delete()) }
    }

    @Synchronized fun prepare(
        identity: String, size: Long, modified: Long,
        checkActive: () -> Unit = {}, open: () -> InputStream
    ): File? {
        require(size <= MAX_BOOK)
        check(dir.isDirectory || dir.mkdirs())
        val name = MessageDigest.getInstance("SHA-256").digest("v1|$size|$modified|$identity".toByteArray())
            .take(16).joinToString("") { "%02x".format(it) }
        val target = File(dir, "$name.epub")
        val original = File(dir, "$name.skip")
        val part = File(dir, "building.part")
        if (part.exists()) check(part.delete())
        if (modified > 0 && size > 0) {
            if (target.length() > 0) {
                target.setLastModified(System.currentTimeMillis())
                return target
            }
            if (original.exists()) {
                original.setLastModified(System.currentTimeMillis())
                return null
            }
        }
        val files = dir.listFiles().orEmpty().sortedBy { it.lastModified() }
        var used = files.sumOf { it.length() }
        var oldest = 0
        fun reserve(bytes: Long) {
            checkActive()
            require(bytes <= minOf(capacity, MAX_BOOK))
            while (used + bytes > capacity || files.size - oldest >= 128) {
                val file = files[oldest++]
                val length = file.length()
                check(file.delete())
                used -= length
            }
            check(dir.usableSpace >= 8L * MIB)
        }
        reserve(1)
        try {
            val changed = open().use { input ->
                val sink = object : FilterOutputStream(part.outputStream()) {
                    var total = 0L
                    var reserved = 0L
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        total += len
                        if (total > reserved) {
                            reserved = minOf(capacity, MAX_BOOK, total + 256 * 1024)
                            require(total <= reserved)
                            reserve(reserved)
                        }
                        out.write(b, off, len)
                    }
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                }
                sink.use { convert(input, it, checkActive) }
            }
            checkActive()
            if (!changed) {
                check(part.delete())
                if (modified > 0 && size > 0) original.writeText("1")
                return null
            }
            check(part.renameTo(target))
            return target
        } finally { part.delete() }
    }

    private fun convert(input: InputStream, output: OutputStream, checkActive: () -> Unit): Boolean {
        var changed = false
        var remaining = 96 * MIB
        var count = 0
        var container = false
        var packageFile = false
        val buffer = ByteArray(32768)
        ZipInputStream(input.buffered(32768)).use { src ->
            ZipOutputStream(output.buffered(32768)).use { dst ->
                dst.setLevel(1)
                while (true) {
                    checkActive()
                    val entry = src.nextEntry ?: break
                    val path = entry.name
                    require(++count <= MAX_ENTRIES && path.length <= 1024)
                    require(!path.startsWith("/") && '\\' !in path && ".." !in path.split('/'))
                    val lower = path.lowercase()
                    require(lower != "meta-inf/encryption.xml" && lower != "meta-inf/signatures.xml")
                    if (path == "META-INF/container.xml") container = true
                    if (lower.endsWith(".opf")) packageFile = true
                    val ext = lower.substringAfterLast('.', "")
                    val dest = ZipEntry(path).apply { time = 315532800000L }
                    if (count == 1) {
                        require(path == "mimetype")
                        val mime = src.limited(64)
                        require(mime.contentEquals(EPUB.toByteArray()))
                        dest.method = ZipEntry.STORED
                        dest.size = mime.size.toLong()
                        dest.crc = CRC32().apply { update(mime) }.value
                        dst.putNextEntry(dest)
                        dst.write(mime)
                    } else {
                        dst.putNextEntry(dest)
                        if (ext in listOf("css", "xhtml", "html", "htm", "xht")) {
                            val bytes = src.limited(minOf(MAX_TEXT, remaining))
                            remaining -= bytes.size
                            require(0.toByte() !in bytes)
                            val text = bytes.decodeToString(throwOnInvalidSequence = true)
                            val result = if (ext == "css") EpubStyles.css(text) else EpubStyles.markup(text)
                            if (result !== text) changed = true
                            dst.write(if (result === text) bytes else result.toByteArray())
                        } else {
                            while (true) {
                                checkActive()
                                val n = src.read(buffer)
                                if (n < 0) break
                                remaining -= n
                                require(remaining >= 0)
                                dst.write(buffer, 0, n)
                            }
                        }
                    }
                    dst.closeEntry()
                }
            }
        }
        require(container && packageFile)
        return changed
    }
}
