package tw.inkpocket.s4.picker

import java.io.File
import java.io.FileNotFoundException

const val AUTHORITY = "tw.inkpocket.s4.picker.documents"
const val PRIMARY = "primary:"
const val EPUB = "application/epub+zip"
const val TEXT = "text/plain"

fun File.bookMime(): String? = when (extension.lowercase()) {
    "epub" -> EPUB
    "txt" -> TEXT
    else -> null
}

fun allowedPath(relative: String): Boolean {
    if (relative.isEmpty()) return true
    if (relative.substringBefore('/').equals("Android", true)) return false
    return relative.split('/').all { part ->
        part.isNotBlank() && !part.startsWith('.') && part.none { it == '\\' || it.isISOControl() }
    }
}

fun selectable(relative: String) = relative.isNotEmpty() && !relative.equals("Download", true) && allowedPath(relative)

fun descendant(parent: String, child: String) = allowedPath(parent) && allowedPath(child) &&
    child.isNotEmpty() && (parent.isEmpty() || child.startsWith("$parent/"))

class BookPaths(volume: File) {
    val root = volume.canonicalFile
    fun id(file: File) = PRIMARY + file.relativeTo(root).invariantSeparatorsPath

    fun resolve(id: String): File {
        if (!id.startsWith(PRIMARY)) throw FileNotFoundException()
        val path = id.removePrefix(PRIMARY)
        if (!allowedPath(path)) throw FileNotFoundException()
        val file = if (path.isEmpty()) root else File(root, path)
        if (file.canonicalFile != file || !file.canRead() ||
            !(file.isDirectory || (file.isFile && file.bookMime() != null))) throw FileNotFoundException()
        return file
    }

    fun children(parent: File, includeFiles: Boolean): List<File> {
        val files = parent.listFiles() ?: throw FileNotFoundException()
        return files.filter {
            allowedPath(id(it).removePrefix(PRIMARY)) &&
                (it.isDirectory || includeFiles && it.bookMime() != null && it.isFile)
        }
    }
}
