package tw.inkpocket.s4

const val PICKER_AUTHORITY = "tw.inkpocket.s4.picker.documents"
private const val ANDROID_STORAGE = "com.android.externalstorage.documents"
private const val IMPORTED_PREFIX = "primary:Books/book/"

// Stable across a single selection, a tree and any overlapping subtree.
// Other providers may issue opaque IDs, so retain their original identities.
fun documentKey(authority: String?, source: String, id: String): Pair<String, String> {
    if (authority != PICKER_AUTHORITY && authority != ANDROID_STORAGE) return source to id
    if (!id.startsWith("primary:") || id.substringAfter(':').split('/').any { it in listOf("", ".", "..") }) {
        return source to id
    }
    if (id.startsWith(IMPORTED_PREFIX)) return SHARED_BOOKS to id.removePrefix(IMPORTED_PREFIX)
    return "content://$authority" to id
}

fun Book.sameFileAs(next: Book): Boolean {
    if (sourceId != next.sourceId || documentId != next.documentId || size != next.size) return false
    return if (isSharedEpub()) modified / 1000 == next.modified / 1000
    else modified == next.modified && uri == next.uri
}
